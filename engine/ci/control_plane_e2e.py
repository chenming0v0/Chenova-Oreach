# SPDX-License-Identifier: AGPL-3.0-only
"""GitHub专用：双真实HTTPS后端、双Engine与透明HTTPS故障代理；不改服务器时钟。"""
import argparse
from contextlib import ExitStack
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import socket
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request

# relay 验收通过文件路径加载本模块，仍从本文件所在目录解析配套证据工具。
sys.path.insert(0, str(Path(__file__).resolve().parent))
from control_plane_e2e_evidence import inspect_test_log


SCENARIOS = [
    ("control_plane_e2e", "real_https_two_engines_register_approve_mtls_probe_revoke_and_isolate"),
    ("control_plane_media", "media_grant_offer_unique_readers_stream_datagram_close_and_manager_cleanup"),
    ("control_plane_media", "media_rejection_diagnostic_approval_cannot_upgrade_and_device_revoke"),
    ("control_plane_media", "media_profile_logout_revokes_retained_transport"),
    ("control_plane_media", "media_authorization_expires_when_control_plane_is_unreachable"),
    ("control_plane_media_lease", "media_both_renew_beyond_initial_window_then_backend_revokes"),
    ("control_plane_media_lease", "media_one_side_cannot_renew_for_the_other"),
    ("control_plane_media_lease", "diagnostic_stays_fixed_and_never_sends_media_lease"),
    ("control_plane_media_lease", "media_stop_revokes_locally_and_deletes_backend_lease"),
]


def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


class FaultProxy(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, port, upstream, cert, key, policy, events):
        super().__init__(("127.0.0.1", port), ProxyRequest)
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.load_cert_chain(cert, key)
        self.socket = context.wrap_socket(self.socket, server_side=True)
        self.upstream = upstream
        self.context = ssl.create_default_context(cafile=cert)
        self.policy = policy
        self.events = events
        self.tokens = {}
        self.lock = threading.Lock()
        self.lost = set()

    def record(self, **value):
        # 不记录Bearer、准入秘密或候选；只保留验收所需的调用与代数。
        with self.lock, self.events.open("a", encoding="utf-8") as output:
            output.write(json.dumps({"monotonic": time.monotonic(), **value}) + "\n")


class ProxyRequest(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def forward(self, method, path, body):
        headers = {k: v for k, v in self.headers.items()
                   if k.lower() in ("authorization", "content-type", "accept", "idempotency-key")}
        request = urllib.request.Request(self.server.upstream + path, data=body,
                                         headers=headers, method=method)
        try:
            response = urllib.request.urlopen(request, context=self.server.context, timeout=12)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            return response.status, response.read(), dict(response.headers)

    def handle_request(self):
        body = self.rfile.read(int(self.headers.get("Content-Length", "0"))) or None
        try:
            policy = json.loads(self.server.policy.read_text(encoding="utf-8"))
        except (FileNotFoundError, json.JSONDecodeError):
            policy = {}
        with self.server.lock:
            device = self.server.tokens.get(self.headers.get("Authorization"), "")
        mode = policy.get("mode")
        selected = policy.get("device_id", device) == device
        session_path = "/v0/sessions/" + policy.get("session_id", "")
        lease_put = self.command == "PUT" and self.path.endswith("/lease") and self.path.startswith("/v0/sessions/")
        generation = json.loads(body)["lease_generation"] if lease_put else None
        blocked = mode == "outage" or (mode == "one_side" and selected and lease_put and self.path == session_path + "/lease")
        key = (device, self.path, generation)
        retry = False
        if mode == "lost_response" and selected and lease_put:
            with self.server.lock:
                retry = key in self.server.lost
        if mode == "lost_response" and selected and self.command == "GET" and self.path.startswith("/v0/sessions"):
            # 在同代重试前阻断GET确认，确保真实重放一次已提交PUT。
            with self.server.lock:
                blocked = any(k[0] == device for k in self.server.lost) and not getattr(self.server, "retried", False)
        if blocked:
            status, payload, headers = 503, b'{"error":{"code":"STORE_UNAVAILABLE"}}', {}
        else:
            if mode == "revoke" and self.command == "GET" and self.path == session_path:
                status, _, _ = self.forward("DELETE", session_path + "/lease", None)
                self.server.record(method="DELETE", path=session_path + "/lease", status=status, injected=True)
            status, payload, headers = self.forward(self.command, self.path, body)
        if self.command == "POST" and self.path == "/v0/devices" and status in (200, 201):
            registration = json.loads(payload)
            with self.server.lock:
                self.server.tokens["Bearer " + registration["device_token"]] = registration["device"]["device_id"]
        record = {"method": self.command, "path": self.path.split("?")[0], "device_id": device,
                  "status": status, "generation": generation, "blocked": blocked}
        if status == 200 and (lease_put or (self.command == "GET" and self.path.startswith("/v0/sessions/"))):
            value = json.loads(payload)
            record.update(revision=value["revision"], expires_at=value["expires_at"], media_lease=value.get("media_lease"),
                          coordination_expires_at=value.get("coordination_expires_at"),
                          admission_present="admission" in value, candidates_present="candidate_sets" in value)
        self.server.record(**record)
        if mode == "lost_response" and selected and lease_put and status == 200:
            with self.server.lock:
                first = not self.server.lost
                if first:
                    self.server.lost.add(key)
                if retry:
                    self.server.retried = True
            if first:
                self.close_connection = True
                return
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.send_header("Cache-Control", "no-store")
        if "Retry-After" in headers:
            self.send_header("Retry-After", headers["Retry-After"])
        self.end_headers()
        self.wfile.write(payload)

    do_GET = do_POST = do_PUT = do_DELETE = handle_request


def stop_process(process):
    process.terminate()
    try:
        process.wait(timeout=5)
    except subprocess.TimeoutExpired:
        process.kill()
        process.wait(timeout=5)


def run_scenario(args, target, name, deadline):
    output = args.output / name
    output.mkdir(parents=True, exist_ok=True)
    env = os.environ.copy()
    policy = output / "fault.json"
    policy.write_text("{}\n", encoding="utf-8")
    events = output / "https-events.jsonl"
    events.write_text("", encoding="utf-8")
    env["OREACH_TEST_FAULT_FILE"] = str(policy.resolve())
    env["OREACH_TEST_HTTP_EVENTS"] = str(events.resolve())
    started = time.monotonic()
    with tempfile.TemporaryDirectory(prefix="oreach-control72-") as temporary, ExitStack() as cleanup:
        for suffix in ("", "_B"):
            directory = Path(temporary) / ("server" + suffix)
            upstream_port, proxy_port = free_port(), free_port()
            url = f"https://127.0.0.1:{proxy_port}"
            subprocess.run([str(args.onexus_bin), "init", "--data-dir", str(directory), "--url", url,
                            "--bind", f"127.0.0.1:{upstream_port}", "--registration", "open",
                            "--no-relay"],
                           check=True, stdout=subprocess.DEVNULL, timeout=30)
            cert = directory / "tls-cert.pem"
            log = cleanup.enter_context((output / ("onexus" + suffix + ".log")).open("wb"))
            process = subprocess.Popen([str(args.onexus_bin), "serve", "--config", str(directory / "config.json")],
                                       stdout=log, stderr=subprocess.STDOUT)
            cleanup.callback(stop_process, process)
            upstream = f"https://127.0.0.1:{upstream_port}"
            context = ssl.create_default_context(cafile=cert)
            ready = time.monotonic() + 15
            while True:
                try:
                    with urllib.request.urlopen(upstream + "/v0/health", context=context, timeout=1) as response:
                        assert json.load(response)["status"] == "ok"
                    break
                except (OSError, ValueError):
                    if time.monotonic() >= ready or process.poll() is not None:
                        raise RuntimeError("真实HTTPS后端启动失败") from None
                    time.sleep(0.1)
            proxy = FaultProxy(proxy_port, upstream, cert, directory / "tls-key.pem", policy, events)
            cleanup.callback(proxy.server_close)
            cleanup.callback(proxy.shutdown)
            threading.Thread(target=proxy.serve_forever, daemon=True).start()
            env["OREACH_TEST_URL" + suffix] = url
            env["OREACH_TEST_PIN" + suffix] = hashlib.sha256(ssl.PEM_cert_to_DER_cert(cert.read_text())).hexdigest()
        command = ["cargo", "test", "--locked", "-p", "oreach-core", "--test", target,
                   name, "--", "--exact", "--ignored", "--nocapture", "--test-threads=1"]
        test_log = output / "control-plane-test.log"
        exit_code = None
        try:
            with test_log.open("w", encoding="utf-8") as log:
                completed = subprocess.run(command, cwd=args.engine, env=env, stdout=log,
                                           stderr=subprocess.STDOUT, check=False,
                                           timeout=max(1, min(360, deadline - time.monotonic())))
                exit_code = completed.returncode
        finally:
            evidence = inspect_test_log(test_log, target, name, exit_code)
            (output / "test-result.json").write_text(json.dumps(evidence, indent=2) + "\n", encoding="utf-8")
        completed.check_returncode()
        if evidence["check"] != "passed":
            raise RuntimeError(evidence["check"])
    return {"name": name, "result": "passed", "seconds": time.monotonic() - started,
            "test_evidence": evidence}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--onexus-bin", type=Path, required=True)
    parser.add_argument("--engine", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--backend-sha", default=os.environ.get("ONEXUS_SHA"))
    args = parser.parse_args()
    if (os.environ.get("GITHUB_ACTIONS") != "true" or os.environ.get("CI") != "true"
            or os.environ.get("RUNNER_ENVIRONMENT") != "github-hosted"):
        raise SystemExit("真实运行只允许GitHub托管Actions；本机仅静态解析")
    args.onexus_bin = args.onexus_bin.resolve()
    assert args.onexus_bin.is_file(), "需要已经云端编译的onexus-server"
    args.output.mkdir(parents=True, exist_ok=True)
    # 失败或超时时保留增量报告与日志，不能留下上次的passed结果。
    report = {"result": "running", "scenarios": [], "https_instances_per_scenario": 2,
              "engine_instances_per_scenario": 2, "backend_sha": args.backend_sha,
              "backend_binary_sha256": hashlib.sha256(args.onexus_bin.read_bytes()).hexdigest(),
              "run_id": os.environ["GITHUB_RUN_ID"], "sha": os.environ["GITHUB_SHA"],
              "run_attempt": os.environ["GITHUB_RUN_ATTEMPT"],
              "media_presented": False, "input_feedback_verified": False,
              "media_backend": "controlled offer/route fixture; real HTTPS, mTLS, streams and datagrams"}
    result_file = args.output / "control-plane-results.json"
    started = time.monotonic()
    try:
        build = ["cargo", "test", "--locked", "-p", "oreach-core", "--no-run"]
        for target in dict(SCENARIOS):
            build.extend(["--test", target])
        with (args.output / "build.log").open("w", encoding="utf-8") as log:
            subprocess.run(build, cwd=args.engine, stdout=log, stderr=subprocess.STDOUT, check=True, timeout=900)
        deadline = time.monotonic() + 1800
        for target, name in SCENARIOS:
            report["active_scenario"] = name
            result_file.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
            report["scenarios"].append(run_scenario(args, target, name, deadline))
        report["result"] = "passed"
        report.pop("active_scenario", None)
    except BaseException as error:
        report["result"] = "failed"
        report["failure_type"] = type(error).__name__
        raise
    finally:
        report["seconds"] = time.monotonic() - started
        result_file.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
