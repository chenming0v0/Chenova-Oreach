# SPDX-License-Identifier: AGPL-3.0-only
"""真实 CF 响应观察器；仅负向场景重放其他会话的完整原始响应。"""
import http.client
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import ssl
import threading
import time
from ticketed_punch_checks import digest, require


class Observer(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, port, upstream_port, cert, key, policy, endpoints, check_grant):
        super().__init__(("127.0.0.1", port), Request)
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.load_cert_chain(cert, key)
        self.socket = context.wrap_socket(self.socket, server_side=True)
        self.context = ssl.create_default_context(cafile=str(cert))
        self.upstream_port, self.policy = upstream_port, policy
        self.endpoints, self.check_grant = endpoints, check_grant
        self.origin = f"https://127.0.0.1:{port}"
        self.lock = threading.Lock()
        self.events, self.tokens, self.sessions, self.grants = [], {}, {}, {}

    def record(self, kind, **details):
        with self.lock:
            self.events.append({"kind": kind, "time": time.time(), **details})

    def observe(self, method, path, token, body, status, payload):
        if status not in (200, 201, 204):
            self.record("http_error", method=method, path_sha256=digest(path), status=status)
            return payload
        value = json.loads(payload) if payload else None
        request = json.loads(body) if body else None
        if path == "/v0/capabilities":
            self.record("capabilities", implementation=value["implementation"],
                        punch=value["features"]["punch"], relay=value["features"]["relay"],
                        stun_endpoints=value["stun_endpoints"], response_sha256=digest(payload))
        if method == "POST" and path == "/v0/devices":
            with self.lock:
                self.tokens["Bearer " + value["device_token"]] = value["device"]["device_id"]
            self.record("registered", device_sha256=digest(value["device"]["device_id"]))
        with self.lock:
            device = self.tokens.get(token)
        if method == "POST" and path.startswith("/v0/sessions/") and path.endswith("/accept"):
            require(value["session_id"] == path.split("/")[3], "accept_session_mismatch")
            require(value["state"] == "accepted" and value["requested_grant"] == "media_session", "accept_contract")
            require(request["expected_grant"] == "media_session", "explicit_host_media_approval")
            require(device == value["target"]["device_id"], "approval_not_target_device")
            with self.lock:
                self.sessions[value["session_id"]] = value
            self.record("accepted", session_sha256=digest(value["session_id"]),
                        devices=[digest(value[p]["device_id"]) for p in ("initiator", "target")])
        if method == "POST" and path == "/v0/sessions":
            require(request["requested_grant"] == "media_session" and value["state"] == "pending", "explicit_client_media_request")
            require(device == value["initiator"]["device_id"], "request_not_initiator_device")
            require(request["target_device_id"] == value["target"]["device_id"], "request_target_mismatch")
            self.record("created", session_sha256=digest(value["session_id"]), device_sha256=digest(device),
                        devices=[digest(value[p]["device_id"]) for p in ("initiator", "target")])
        if method == "POST" and path.endswith("/punch_grants"):
            sid = path.split("/")[3]
            with self.lock:
                session = self.sessions[sid]
            peer = next(session[p]["device_id"] for p in ("initiator", "target") if session[p]["device_id"] != device)
            summary = self.check_grant(value, session, device, peer, request["probe_public_key"], self.endpoints, int(time.time()))
            with self.lock:
                self.grants[(sid, device)] = payload
            policy = json.loads(self.policy.read_text(encoding="utf-8"))
            delivered, replayed = payload, policy.get("mode") == "replay_grant"
            if replayed:
                original = policy["session_id"]
                require(original != sid, "replay_same_session")
                with self.lock:
                    delivered = self.grants[(original, device)]
                require(json.loads(delivered)["expires_at"] > time.time(), "replay_expired_before_delivery")
            sent = json.loads(delivered)
            self.record("grant", **{k: summary[k] for k in
                        ("session_sha256", "device_sha256", "ticket_sha256", "expires_at")},
                        endpoints=[[e["host"], e["port"]] for e in value["udp_endpoints"]],
                        response_sha256=digest(payload), delivered_response_sha256=digest(delivered),
                        delivered_ticket_sha256=digest(sent["ticket"]),
                        delivered_session_sha256=digest(sent["session_id"]), replayed=replayed)
            return delivered
        if method == "PUT" and path.endswith("/candidates"):
            require(device is not None, "candidate_device_unknown")
            require(value["session_id"] == path.split("/")[3]
                    and value["candidate_generation"] == request["candidate_generation"], "candidate_receipt_mismatch")
            self.record("candidates", session_sha256=digest(path.split("/")[3]),
                        device_sha256=digest(device), candidate_generation=request["candidate_generation"],
                        candidates=request["candidates"])
        if method == "POST" and path.endswith("/close"):
            require(value["state"] == "closed" and value["session_id"] == path.split("/")[3], "close_contract")
            self.record("closed", session_sha256=digest(value["session_id"]))
        if method == "DELETE" and path.startswith("/v0/devices/"):
            self.record("device_revoked", device_sha256=digest(path.split("/")[3]))
        return payload


class Request(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_request(self):
        upstream = None
        try:
            body = self.rfile.read(int(self.headers.get("Content-Length", "0"))) or None
            headers = {key: value for key, value in self.headers.items()
                       if key.lower() in ("authorization", "content-type", "accept", "idempotency-key")}
            # 保留真实公开 origin；Worker 的 origin 校验与设备注册证明必须一致。
            headers["Host"] = self.server.origin.removeprefix("https://")
            upstream = http.client.HTTPSConnection("127.0.0.1", self.server.upstream_port,
                                                   context=self.server.context, timeout=8)
            upstream.request(self.command, self.path, body, headers)
            response = upstream.getresponse()
            payload = response.read()
            delivered = self.server.observe(self.command, self.path.split("?")[0],
                                            self.headers.get("Authorization"), body, response.status, payload)
            self.send_response(response.status)
            for key, value in response.getheaders():
                if key.lower() not in ("content-length", "transfer-encoding", "connection", "server", "date"):
                    self.send_header(key, value)
            self.send_header("Content-Length", str(len(delivered)))
            self.end_headers()
            self.wfile.write(delivered)
        except (BrokenPipeError, ConnectionResetError):
            # 客户端显式取消可以关闭已在转发中的 HTTPS 请求。
            self.close_connection = True
        except Exception as error:
            self.server.record("observer_error", error_type=type(error).__name__)
            self.close_connection = True
        finally:
            if upstream:
                upstream.close()

    do_GET = do_POST = do_PUT = do_DELETE = do_request
