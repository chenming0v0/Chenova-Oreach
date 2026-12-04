# SPDX-License-Identifier: AGPL-3.0-only
"""纯内存/mock 回归，所有合成数据仅用于校验器测试，不是 E2E 证据。"""
import copy
from io import BytesIO
import json
from pathlib import Path
import socket
import struct
import tempfile
import threading
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch
import zlib

import ticketed_punch_capture as capture
import ticketed_punch_checks as checks
import ticketed_punch_diagnostics as diagnostics
import ticketed_punch_proxy as proxy
import ticketed_punch_run as runner


def fixture():
    """明确是内存夹具；不签名、不联网。"""
    devices = [checks.digest("client"), checks.digest("host")]
    ids = [checks.digest(v) for v in ("cancel", "primary", "replay", "revoke")]
    events = [{"kind": "capabilities", "implementation": "cf_edge", "punch": True,
               "relay": False, "stun_endpoints": [], "time": 0},
              {"kind": "closed", "session_sha256": ids[0], "time": 1}]
    marks = [{"stage": stage, "session_sha256": sid, "time": time} for stage, sid, time in zip(
        checks.STAGES, (ids[0], ids[1], ids[1], ids[2], ids[2], ids[3], ids[3], checks.digest("")),
        (2, 10, 12, 16, 18, 26, 28, 30))]
    events.extend({"kind": "registered", "device_sha256": device, "time": .1} for device in devices)
    events.extend({"kind": "created", "session_sha256": sid, "device_sha256": devices[0],
                   "devices": devices, "time": time} for sid, time in zip(ids, (.5, 2.5, 12.5, 18.5)))
    packets = []
    for index, base in ((1, 3), (3, 19)):
        events.append({"kind": "accepted", "session_sha256": ids[index], "devices": devices, "time": base})
        for peer in range(2):
            ticket = checks.digest(f"unit-only-{index}-{peer}")
            response = checks.digest(f"unit-response-{index}-{peer}")
            local = ["127.0.0.1", 20000 + index * 10 + peer]
            other = ["127.0.0.1", 20000 + index * 10 + 1 - peer]
            remote = ["127.0.0.1", 30000]
            transaction = f"{index:02x}{peer:02x}" + "00" * 10
            events.extend([
                {"kind": "grant", "session_sha256": ids[index], "device_sha256": devices[peer],
                 "ticket_sha256": ticket, "delivered_ticket_sha256": ticket, "replayed": False,
                 "response_sha256": response, "delivered_response_sha256": response,
                 "delivered_session_sha256": ids[index], "endpoints": [remote], "time": base + 1,
                 "expires_at": base + 30},
                {"kind": "candidates", "session_sha256": ids[index], "device_sha256": devices[peer],
                 "candidate_generation": 1,
                 "candidates": [{"kind": "host", "transport": "udp", "address": local[0], "port": local[1]}], "time": base + 4},
            ])
            packets.extend([
                {"kind": "stun_request", "ticket_sha256": ticket, "transaction": transaction,
                 "source": local, "destination": remote, "time": base + 2},
                {"kind": "stun_response", "transaction": transaction, "mapped": local,
                 "source": remote, "destination": local, "time": base + 3},
                {"kind": "quic", "source": local, "destination": other, "time": base + 5},
            ])
    events.append({"kind": "accepted", "session_sha256": ids[2], "devices": devices, "time": 13})
    for peer in range(2):
        original = next(e for e in events if e["kind"] == "grant" and e["session_sha256"] == ids[1]
                        and e["device_sha256"] == devices[peer])
        events.extend([
            {**original, "session_sha256": ids[2], "time": 14, "replayed": True,
             "ticket_sha256": checks.digest(f"unit-replay-fresh-{peer}"),
             "response_sha256": checks.digest(f"unit-replay-response-{peer}")},
            {"kind": "candidates", "session_sha256": ids[2], "device_sha256": devices[peer],
             "candidate_generation": 1,
             "candidates": [{"kind": "host", "transport": "udp", "address": "127.0.0.1", "port": 20100 + peer}], "time": 15},
        ])
        packets.append({"kind": "quic", "source": ["127.0.0.1", 20100 + peer],
                        "destination": ["127.0.0.1", 20101 - peer], "time": 15.5})
    events.extend({"kind": "closed", "session_sha256": sid, "time": time} for sid, time in ((ids[1], 11), (ids[2], 17)))
    events.append({"kind": "device_revoked", "device_sha256": devices[1], "time": 27})
    return events, packets, marks


class EvidenceTests(unittest.TestCase):
    def test_complete_memory_fixture(self):
        result = checks.verify(*fixture())
        self.assertEqual(result["foreign_response_rejections"], 2)
        self.assertFalse(result["public_nat_verified"])

    def test_realistic_missing_or_mismatched_evidence_fails(self):
        changes = [
            lambda e, p, m: e[0].update(punch=False),
            lambda e, p, m: e[0].update(stun_endpoints=[{"host": "127.0.0.1", "port": 30000}]),
            lambda e, p, m: e.append({"kind": "observer_error"}),
            lambda e, p, m: e.__setitem__(slice(None), [v for v in e if v["kind"] != "grant"]),
            lambda e, p, m: p.clear(),
            lambda e, p, m: p[0].update(source=["127.0.0.1", 19999]),
            lambda e, p, m: p[0].update(destination=["127.0.0.1", 39999]),
            lambda e, p, m: p[0].update(time=100),
            lambda e, p, m: p[1].update(source=["127.0.0.1", 39999]),
            lambda e, p, m: p[1].update(transaction="wrong"),
            lambda e, p, m: p[1].update(mapped=["127.0.0.1", 19999]),
            lambda e, p, m: p[2].update(source=["127.0.0.1", 19999]),
            lambda e, p, m: p[2].update(time=1),
            lambda e, p, m: p.append(copy.deepcopy(p[0])),
            lambda e, p, m: m.pop(),
            lambda e, p, m: m[2].update(session_sha256="wrong"),
            lambda e, p, m: e.append({"kind": "grant", "session_sha256": m[0]["session_sha256"]}),
        ]
        for index, change in enumerate(changes):
            with self.subTest(index=index):
                evidence = fixture()
                change(*evidence)
                with self.assertRaises(checks.CheckError):
                    checks.verify(*evidence)

    def test_four_sessions_share_the_registered_pair_and_order(self):
        def first(events, kind):
            return next(e for e in events if e["kind"] == kind)
        changes = [
            lambda e, p, m: first(e, "device_revoked").update(device_sha256=checks.digest("unrelated")),
            lambda e, p, m: e.__setitem__(slice(None), [v for v in e if v["kind"] != "created"]),
            lambda e, p, m: first(e, "created").update(devices=[checks.digest("client"), checks.digest("other")]),
            lambda e, p, m: first(e, "registered").update(device_sha256=checks.digest("other")),
            lambda e, p, m: e.append({**first(e, "created"), "session_sha256": checks.digest("extra")}),
            lambda e, p, m: next(v for v in e if v["kind"] == "closed" and v["session_sha256"] == m[1]["session_sha256"]).update(time=9),
            lambda e, p, m: first(e, "grant").update(delivered_response_sha256="changed"),
            lambda e, p, m: first(e, "grant").update(delivered_session_sha256="other"),
            lambda e, p, m: first(e, "candidates").update(candidate_generation=2),
            lambda e, p, m: m[0].update(time=11),
            lambda e, p, m: m[-1].update(session_sha256="still-active"),
            lambda e, p, m: p.append({**p[0], "ticket_sha256": checks.digest("unattributed")}),
        ]
        for index, change in enumerate(changes):
            with self.subTest(index=index):
                evidence = fixture()
                change(*evidence)
                with self.assertRaises(checks.CheckError):
                    checks.verify(*evidence)

    def test_replay_lifecycle_covers_late_packets_and_fallback_socket(self):
        for mutation in ("before_approval", "early_candidates", "late_candidates", "fresh_after_close", "wrong_socket"):
            with self.subTest(mutation=mutation):
                e, p, m = fixture()
                replay = next(v for v in e if v.get("replayed"))
                candidate = next(v for v in e if v["kind"] == "candidates"
                                 and v["session_sha256"] == replay["session_sha256"])
                if mutation == "before_approval":
                    replay["time"] = 12.5
                elif mutation == "early_candidates":
                    candidate["time"] = 13.5
                elif mutation == "late_candidates":
                    candidate["time"] = 17
                elif mutation == "fresh_after_close":
                    p.append({**p[0], "ticket_sha256": replay["ticket_sha256"], "time": 18.5})
                else:
                    candidate["candidates"][0]["port"] = 29999
                with self.assertRaises(checks.CheckError):
                    checks.verify(e, p, m)

    def test_foreign_response_must_be_real_live_and_unused(self):
        for field, bad in (("replayed", False), ("delivered_response_sha256", "invented"),
                           ("delivered_ticket_sha256", "invented"), ("time", 99),
                           ("delivered_session_sha256", "current-session")):
            with self.subTest(field=field):
                e, p, m = fixture()
                next(v for v in e if v.get("replayed"))[field] = bad
                with self.assertRaises(checks.CheckError):
                    checks.verify(e, p, m)
        e, p, m = fixture()
        replay = next(v for v in e if v.get("replayed"))
        p.append({**p[0], "time": 14.5, "ticket_sha256": replay["delivered_ticket_sha256"]})
        with self.assertRaises(checks.CheckError):
            checks.verify(e, p, m)

    def test_zero_ignored_wrong_name_and_nonzero_tests_fail(self):
        valid = f"test {checks.CASE} ... ok\ntest result: ok. 1 passed; 0 failed; 0 ignored;"
        checks.test_completed(0, valid)
        for code, log in ((1, valid), (0, valid.replace("1 passed", "0 passed")),
                          (0, valid.replace("0 ignored", "1 ignored")), (0, valid.replace(checks.CASE, "other"))):
            with self.assertRaises(checks.CheckError):
                checks.test_completed(code, log)


class DiagnosticsTests(unittest.TestCase):
    def test_rust_panic_locations_use_only_known_source_paths(self):
        source = "engine/core/tests/ticketed_punch.rs"
        for location, thread in (("core/tests/ticketed_punch.rs", "'unit'"),
                                 (source, "'unit' (123)"),
                                 ("/private-unit-prefix/" + source, "'private-unit-thread' (456)")):
            with self.subTest(location=location):
                log = f"thread {thread} panicked at {location}:136:5:\nprivate-unit-payload\n"
                result = diagnostics.summarize_engine_log(log, {source: "unit-hash"})
                self.assertEqual(result, {"log_sha256": checks.digest(log), "panic_count": 1,
                                         "panic_locations": [{"file": source, "line": 136, "column": 5}]})
                self.assertNotIn("private-unit", json.dumps(result))

    def test_unknown_panic_paths_and_messages_are_not_exported(self):
        log = ("thread 'private-unit-thread' panicked at /private-unit-path/unknown.rs:10:2:\n"
               "called Result::unwrap() on Err: Bearer private-unit-token p1.private-unit-ticket\n")
        result = diagnostics.summarize_engine_log(log, ["engine/core/tests/ticketed_punch.rs"])
        self.assertEqual(result, {"log_sha256": checks.digest(log), "panic_count": 1, "panic_locations": []})
        self.assertNotIn("private-unit", json.dumps(result))

    def test_log_without_panic_does_not_imply_success(self):
        for log in ("", "private-unit-error", f"test {checks.CASE} ... ok\n"):
            result = diagnostics.summarize_engine_log(log, [])
            self.assertEqual(result, {"log_sha256": checks.digest(log), "panic_count": 0, "panic_locations": []})
            with self.assertRaisesRegex(checks.CheckError, "engine_test_failed"):
                checks.test_completed(101, log)


class CaptureTests(unittest.TestCase):
    def request(self):
        username = b"p1.memory-fixture-only.mac"
        attrs = struct.pack("!HH", 6, len(username)) + username
        attrs += bytes(-len(attrs) % 4)
        data = struct.pack("!HHI", 1, len(attrs) + 8, capture.COOKIE) + bytes(range(12)) + attrs
        return data + struct.pack("!HHI", 0x8028, 4, zlib.crc32(data) ^ 0x5354554E)

    def pcap(self, payload):
        udp = struct.pack("!HHHH", 20001, 30000, 8 + len(payload), 0) + payload
        ip = struct.pack("!BBHHHBBH4s4s", 0x45, 0, 20 + len(udp), 0, 0, 64, 17, 0,
                         socket.inet_aton("127.0.0.1"), socket.inet_aton("127.0.0.1"))
        frame = bytes(12) + b"\x08\x00" + ip + udp
        return (b"\xd4\xc3\xb2\xa1" + struct.pack("<HHIIII", 2, 4, 0, 0, 262144, 1)
                + struct.pack("<IIII", 5, 100000, len(frame), len(frame)) + frame)

    def test_passive_request_decode_and_redaction(self):
        parsed = capture.read_pcap(self.pcap(self.request()))
        self.assertEqual(parsed[0]["source"], ["127.0.0.1", 20001])
        self.assertEqual(parsed[0]["time"], 5.1)
        self.assertNotIn("p1.memory", json.dumps(parsed))

    def test_ornova_indication_does_not_count_as_ticket_or_quic(self):
        data = struct.pack("!HHI", 0x11, 8, capture.COOKIE) + bytes(range(12))
        data += struct.pack("!HHI", 0x8028, 4, zlib.crc32(data) ^ 0x5354554E)
        parsed = capture.read_pcap(self.pcap(data))
        self.assertEqual(parsed[0]["kind"], "stun_indication")
        self.assertNotIn("ticket_sha256", parsed[0])
        e, p, m = fixture()
        p[:] = [v for v in p if v["kind"] != "stun_request"] + parsed
        with self.assertRaises(checks.CheckError):
            checks.verify(e, p, m)

    def test_xor_response(self):
        mapped = b"\0\1" + struct.pack("!H", 20001 ^ (capture.COOKIE >> 16))
        mapped += (int.from_bytes(socket.inet_aton("127.0.0.1"), "big") ^ capture.COOKIE).to_bytes(4, "big")
        data = struct.pack("!HHI", 0x101, 12, capture.COOKIE) + bytes(range(12)) + struct.pack("!HH", 0x20, 8) + mapped
        self.assertEqual(capture.stun(data)["mapped"], ["127.0.0.1", 20001])
        with self.assertRaises(checks.CheckError):
            capture.stun(data[:-1])

    def test_bad_crc_length_duplicate_and_truncated_capture(self):
        raw = self.request()
        bad_crc = raw[:-1] + bytes([raw[-1] ^ 1])
        for bad in (bad_crc, raw[:12], raw[:-1], raw + raw[20:]):
            with self.assertRaises(checks.CheckError):
                capture.stun(bad)
        data = self.pcap(raw)
        for bad in (data[:23], data[:-1], data[:28], b"xxxx" + data[4:]):
            with self.assertRaises(checks.CheckError):
                capture.read_pcap(bad)


class OrchestrationTests(unittest.TestCase):
    def test_local_and_self_hosted_blocked_before_network(self):
        for environment in ({}, {"GITHUB_ACTIONS": "true", "CI": "true", "RUNNER_ENVIRONMENT": "self-hosted"}):
            with patch.dict("os.environ", environment, clear=True), self.assertRaises(checks.CheckError):
                runner.require_cloud()

    def test_client_nonzero_and_timeout_are_never_swallowed_and_process_is_reaped(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "cert").write_text("unit-only", encoding="utf-8")
            runtime, observer = Mock(), Mock()
            runtime.temp, runtime.processes = root, []
            observer.origin = "https://127.0.0.1:40000"
            for timeout in (False, True):
                process = Mock()
                if timeout:
                    process.wait.side_effect = runner.subprocess.TimeoutExpired("unit", 240)
                else:
                    process.wait.return_value = 9
                with runner.ExitStack() as stack, patch.object(runner.ssl, "PEM_cert_to_DER_cert", return_value=b"unit"), \
                        patch.object(runner.subprocess, "Popen", return_value=process) as launch:
                    if timeout:
                        with self.assertRaises(runner.subprocess.TimeoutExpired):
                            runner.run_clients(runtime, root / "test", observer, root / "cert", root / "policy", stack)
                    else:
                        code, log, _ = runner.run_clients(runtime, root / "test", observer, root / "cert", root / "policy", stack)
                        with self.assertRaises(checks.CheckError):
                            checks.test_completed(code, log)
                    runtime.stop.assert_called_with(process)
                    self.assertIn("--exact", launch.call_args.args[0])
                    self.assertIn("--ignored", launch.call_args.args[0])

    def test_capture_drops_fail(self):
        runtime, process = Mock(), Mock()
        process.wait.return_value = 0
        errors = Mock()
        errors.read_text.return_value = "2 packets dropped by kernel"
        with self.assertRaises(checks.CheckError):
            runner.finish_capture(runtime, process, Mock(), errors)
        runtime.stop.assert_called_once_with(process)

    def test_forward_preserves_capabilities_bytes_and_public_host(self):
        handler = object.__new__(proxy.Request)
        handler.command, handler.path = "GET", "/v0/capabilities"
        handler.headers, handler.rfile, handler.wfile = {}, BytesIO(), BytesIO()
        handler.server = Mock(origin="https://127.0.0.1:40000", upstream_port=40001)
        raw = b'{"features":{"punch":false}}'
        handler.server.observe.side_effect = lambda *_: raw
        connection = Mock()
        connection.getresponse.return_value = Mock(status=200)
        connection.getresponse.return_value.read.return_value = raw
        connection.getresponse.return_value.getheaders.return_value = [("Cache-Control", "no-store")]
        handler.send_response, handler.send_header, handler.end_headers = Mock(), Mock(), Mock()
        with patch.object(proxy.http.client, "HTTPSConnection", return_value=connection):
            handler.do_request()
        self.assertEqual(handler.wfile.getvalue(), raw)
        self.assertEqual(connection.request.call_args.args[3]["Host"], "127.0.0.1:40000")
        connection.close.assert_called_once()

    def test_tls_verification_failure_is_redacted_and_fails_evidence(self):
        handler = object.__new__(proxy.Request)
        handler.command, handler.path = "GET", "/v0/capabilities"
        handler.headers, handler.rfile, handler.wfile = {"Authorization": "Bearer private-unit-token"}, BytesIO(), BytesIO()
        observer = object.__new__(proxy.Observer)
        observer.lock, observer.events = threading.Lock(), []
        observer.origin, observer.upstream_port, observer.context = "https://127.0.0.1:40000", 40001, Mock()
        handler.server = observer
        connection = Mock()
        connection.request.side_effect = proxy.ssl.SSLCertVerificationError("private-unit-token")
        with patch.object(proxy.http.client, "HTTPSConnection", return_value=connection):
            handler.do_request()
        self.assertTrue(handler.close_connection)
        self.assertEqual(handler.wfile.getvalue(), b"")
        self.assertEqual(observer.events[0]["error_type"], "SSLCertVerificationError")
        self.assertNotIn("private-unit-token", json.dumps(observer.events))
        connection.close.assert_called_once()
        events, packets, marks = fixture()
        events.extend(observer.events)
        with self.assertRaisesRegex(checks.CheckError, "https_observer_failed"):
            checks.verify(events, packets, marks)

    def test_observer_binds_creation_approval_and_candidate_receipt(self):
        observer = object.__new__(proxy.Observer)
        observer.lock, observer.events, observer.sessions = threading.Lock(), [], {}
        observer.tokens = {"Bearer client": "client", "Bearer host": "host"}
        value = {"session_id": "session", "state": "pending", "requested_grant": "media_session",
                 "initiator": {"device_id": "client"}, "target": {"device_id": "host"}}
        body = {"target_device_id": "host", "requested_grant": "media_session"}
        raw = json.dumps(value).encode()
        self.assertEqual(observer.observe("POST", "/v0/sessions", "Bearer client", json.dumps(body).encode(), 201, raw), raw)
        self.assertEqual(observer.events[-1]["devices"], [checks.digest("client"), checks.digest("host")])
        with self.assertRaisesRegex(checks.CheckError, "request_target_mismatch"):
            observer.observe("POST", "/v0/sessions", "Bearer client",
                             json.dumps({**body, "target_device_id": "other"}).encode(), 201, raw)
        accepted = json.dumps({**value, "state": "accepted"}).encode()
        approval = b'{"expected_grant":"media_session","expected_revision":1}'
        observer.observe("POST", "/v0/sessions/session/accept", "Bearer host", approval, 200, accepted)
        with self.assertRaisesRegex(checks.CheckError, "accept_session_mismatch"):
            observer.observe("POST", "/v0/sessions/other/accept", "Bearer host", approval, 200, accepted)
        candidates = {"candidate_generation": 1, "candidates": [
            {"kind": "host", "transport": "udp", "address": "127.0.0.1", "port": 20001, "expires_at": 150}]}
        receipt = {"session_id": "session", "candidate_generation": 1, "session_revision": 3}
        observer.observe("PUT", "/v0/sessions/session/candidates", "Bearer client",
                         json.dumps(candidates).encode(), 200, json.dumps(receipt).encode())
        self.assertEqual(observer.events[-1]["candidate_generation"], 1)
        for bad in ({**receipt, "session_id": "other"}, {**receipt, "candidate_generation": 2}):
            with self.assertRaisesRegex(checks.CheckError, "candidate_receipt_mismatch"):
                observer.observe("PUT", "/v0/sessions/session/candidates", "Bearer client",
                                 json.dumps(candidates).encode(), 200, json.dumps(bad).encode())
        with self.assertRaisesRegex(checks.CheckError, "close_contract"):
            observer.observe("POST", "/v0/sessions/other/close", "Bearer client", b'{}', 200,
                             json.dumps({**value, "state": "closed"}).encode())
        self.assertNotIn("Bearer", json.dumps(observer.events))

    def test_observer_replays_only_original_response(self):
        with tempfile.TemporaryDirectory() as directory:
            observer = object.__new__(proxy.Observer)
            observer.lock = threading.Lock()
            observer.events, observer.tokens, observer.grants = [], {"Bearer device": "client"}, {}
            observer.endpoints = [{"host": "127.0.0.1", "port": 30000, "transport": "udp"}]
            observer.sessions = {sid: {"initiator": {"device_id": "client"}, "target": {"device_id": "host"}}
                                 for sid in ("first", "second")}
            observer.policy = Path(directory) / "policy"
            observer.policy.write_text("{}", encoding="utf-8")
            observer.check_grant = lambda v, *_: {"session_sha256": checks.digest(v["session_id"]),
                "device_sha256": checks.digest(v["device_id"]), "ticket_sha256": checks.digest(v["ticket"]),
                "expires_at": v["expires_at"]}
            original = json.dumps({"session_id": "first", "device_id": "client", "ticket": "memory-only-first",
                                   "expires_at": 101, "udp_endpoints": observer.endpoints}).encode()
            body = b'{"probe_public_key":"memory-only"}'
            with patch.object(proxy.time, "time", return_value=100):
                self.assertEqual(observer.observe("POST", "/v0/sessions/first/punch_grants", "Bearer device", body, 200, original), original)
                observer.policy.write_text('{"mode":"replay_grant","session_id":"first"}', encoding="utf-8")
                fresh = original.replace(b"first", b"second")
                self.assertEqual(observer.observe("POST", "/v0/sessions/second/punch_grants", "Bearer device", body, 200, fresh), original)
            self.assertTrue(observer.events[-1]["replayed"])
            self.assertNotIn("memory-only-first", json.dumps(observer.events))
            with patch.object(proxy.time, "time", return_value=102), self.assertRaises(checks.CheckError):
                observer.observe("POST", "/v0/sessions/second/punch_grants", "Bearer device", body, 200, fresh)


class MainLifecycleTests(unittest.TestCase):
    def test_isolated_worker_uses_real_optin_configuration(self):
        with tempfile.TemporaryDirectory() as temporary, runner.ExitStack() as stack:
            directory = Path(temporary)
            edge = directory / "source/cf-edge"
            edge.mkdir(parents=True)
            (edge / "wrangler.jsonc").write_text('{"compatibility_date":"2026-01-01"}', encoding="utf-8")
            runtime = Mock(root=directory / "source", temp=directory, wrangler=["mock-node", "mock-wrangler"])
            runtime.port.side_effect = [40000, 40001]
            observer = Mock(origin="https://127.0.0.1:40000", lock=threading.Lock(), events=[])
            modules = {"cf_punch_checks": SimpleNamespace(check_grant=Mock()),
                       "cf_punch_runtime": SimpleNamespace(Api=Mock())}
            endpoint = {"host": "127.0.0.1", "port": 30000, "transport": "udp"}
            with patch.dict("sys.modules", modules), patch.object(runner, "Observer", return_value=observer), \
                    patch.object(runner.threading, "Thread"):
                runner.start_cf(runtime, "unit-only-secret", [endpoint], "unit-cert", "unit-key", directory / "policy", stack)
            config = json.loads((directory / "cf/wrangler.json").read_text(encoding="utf-8"))
            self.assertEqual(config["vars"]["PUNCH_ENABLED"], "true")
            self.assertEqual(json.loads(config["vars"]["PUNCH_UDP_ENDPOINTS"]), [endpoint])
            self.assertEqual(config["vars"]["PUBLIC_ORIGIN"], observer.origin)
            self.assertNotIn("PUNCH_TICKET_SECRET", config["vars"])
            self.assertEqual((directory / "cf/.dev.vars").read_text(encoding="utf-8"), "PUNCH_TICKET_SECRET=unit-only-secret\n")
            self.assertNotIn("PUNCH_ENABLED", json.loads((edge / "wrangler.jsonc").read_text(encoding="utf-8")))
            runtime.start.assert_called_once()

    def simulate(self, fault):
        events, packets, marks = fixture()
        if fault == "gate":
            events[0]["punch"] = False
        observer = SimpleNamespace(lock=threading.Lock(), events=events)
        api, runtime = Mock(), Mock()
        api.call.return_value = {"implementation": "cf_edge", "features": {"punch": fault != "gate", "relay": False}}
        runtime.port.return_value = 30000
        runtime.rust.return_value = {"config": {"tls_cert": "memory-cert", "tls_key": "memory-key"}}
        runtime.processes = []
        log = f"test {checks.CASE} ... ok\ntest result: ok. 1 passed; 0 failed; 0 ignored;"
        code = 1 if fault == "exit" else 0
        if fault in ("panic", "capture"):
            code, marks = 101, marks[:2]
            log = (f"thread '{checks.CASE}' (123) panicked at core/tests/ticketed_punch.rs:136:5:\n"
                   "private-unit-panic-payload\n")
        with tempfile.TemporaryDirectory() as temporary:
            output = Path(temporary) / "unit-evidence.json"
            output.write_text('{"status":"passed","stale":true}', encoding="utf-8")
            env = {"GITHUB_RUN_ID": "memory-only", "GITHUB_RUN_ATTEMPT": "1", "GITHUB_SHA": "unit",
                   "RUNNER_ENVIRONMENT": "unit-test-only", "GITHUB_REPOSITORY": "unit-only"}
            modules = {"cf_punch_checks": SimpleNamespace(b64=lambda _: "memory-only"),
                       "cf_punch_runtime": SimpleNamespace(Runtime=Mock(return_value=runtime))}
            arguments = ["unit", "--onexus-source", temporary, "--build-messages", temporary, "--output", str(output)]
            with patch.dict(runner.os.environ, env, clear=True), patch.dict("sys.modules", modules), \
                    patch.object(runner, "require_cloud"), patch.object(runner.sys, "argv", arguments), \
                    patch.object(runner, "provenance", return_value=(Path(temporary) / "unit", {
                        "validation": "memory_only", "oreach_source_sha256": {"engine/core/tests/ticketed_punch.rs": "unit-hash"}})), \
                    patch.object(runner, "start_cf", return_value=(observer, api)), \
                    patch.object(runner, "start_capture", return_value=(Mock(), Mock(), Mock())), \
                    patch.object(runner, "finish_capture", return_value=packets) as capture_done, \
                    patch.object(runner, "run_clients") as clients:
                clients.return_value = (code, log, marks)
                if fault == "capture":
                    capture_done.side_effect = checks.CheckError("capture_dropped_packets_or_missing_statistics")
                if fault == "timeout":
                    clients.side_effect = runner.subprocess.TimeoutExpired("memory-only", 240)
                if fault == "cleanup":
                    runtime.close.side_effect = RuntimeError("memory-only")
                if fault:
                    with self.assertRaises((checks.CheckError, runner.subprocess.TimeoutExpired, RuntimeError)):
                        runner.main()
                else:
                    runner.main()
            result = json.loads(output.read_text(encoding="utf-8"))
            runtime.close.assert_called_once()
            self.assertNotIn("stale", result)
            self.assertEqual(result["status"], "failed" if fault else "passed")
            self.assertEqual(result["schema_version"], 2)
            self.assertFalse(result["production_feature_enabled"])
            self.assertEqual(result["test_runtime_capabilities"]["punch"], fault != "gate")
            self.assertNotIn("production_capabilities", result)
            if fault == "gate":
                self.assertEqual(result["check"], "production_punch_gate_disabled")
            return result

    def test_incremental_evidence_cleanup_and_failure_propagation(self):
        for fault in (None, "gate", "exit", "timeout", "cleanup"):
            with self.subTest(fault=fault):
                self.simulate(fault)

    def test_failed_engine_diagnostics_survive_capture_validation(self):
        for fault, check in (("panic", "engine_test_failed"), ("capture", "capture_dropped_packets_or_missing_statistics")):
            with self.subTest(fault=fault):
                result = self.simulate(fault)
                self.assertEqual(result["engine_exit_code"], 101)
                self.assertEqual(result["check"], check)
                self.assertEqual([v["stage"] for v in result["engine_checkpoints"]], list(checks.STAGES[:2]))
                self.assertEqual(result["engine_diagnostics"]["panic_count"], 1)
                self.assertEqual(result["engine_diagnostics"]["panic_locations"], [
                    {"file": "engine/core/tests/ticketed_punch.rs", "line": 136, "column": 5}])
                self.assertNotIn("private-unit-panic-payload", json.dumps(result))

    def test_capture_start_does_not_require_first_udp_packet(self):
        with tempfile.TemporaryDirectory() as temporary, runner.ExitStack() as stack:
            runtime = SimpleNamespace(temp=Path(temporary), processes=[])
            process = Mock()
            def start(*_args, **_kwargs):
                (runtime.temp / "capture.log").write_text("listening on lo, link-type EN10MB (Ethernet)\n", encoding="utf-8")
                return process
            with patch.object(runner.subprocess, "Popen", side_effect=start):
                actual, pcap, _ = runner.start_capture(runtime, stack)
            self.assertIs(actual, process)
            self.assertFalse(pcap.exists())


if __name__ == "__main__":
    unittest.main()
