# SPDX-License-Identifier: AGPL-3.0-only
"""GitHub-hosted：实际双 Engine → CF 签票 → Rust UDP → 原 socket QUIC/TLS。"""
import argparse
from contextlib import ExitStack
import json
import os
from pathlib import Path
import re
import secrets
import signal
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import tomllib

from ticketed_punch_capture import read_pcap
from ticketed_punch_checks import CASE, ONEXUS_SHA, ORNOVA_SHA, CheckError, digest, one, require, test_completed, verify
from ticketed_punch_diagnostics import summarize_engine_log
from ticketed_punch_proxy import Observer

ROOT = Path(__file__).resolve().parents[2]


def require_cloud():
    require(os.environ.get("GITHUB_ACTIONS") == "true" and os.environ.get("CI") == "true"
            and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted" and sys.platform == "linux",
            "github_hosted_linux_required")


def git(root, *args):
    return subprocess.check_output(["git", *args], cwd=root, timeout=15).decode().strip()


def provenance(backend, binaries, build_messages):
    require(git(backend, "rev-parse", "HEAD") == ONEXUS_SHA, "onexus_pin_mismatch")
    require(not git(backend, "diff", "HEAD", "--"), "onexus_source_modified")
    require(not git(ROOT, "diff", "HEAD", "--", "engine", "tests/transport", ".github/workflows/engine-control2.yml",
                    "tests/media/manager/support.rs"), "oreach_source_modified")
    manifest = tomllib.loads((ROOT / "engine/Cargo.toml").read_text(encoding="utf-8"))
    require(manifest["workspace"]["dependencies"]["ornova"]["rev"] == ORNOVA_SHA, "ornova_manifest_pin")
    lock = tomllib.loads((ROOT / "engine/Cargo.lock").read_text(encoding="utf-8"))
    ornova = one([p for p in lock["package"] if p["name"] == "ornova"], "ornova_lock_missing")
    require(ornova["source"].endswith("#" + ORNOVA_SHA), "ornova_lock_pin")
    messages = [json.loads(line) for line in build_messages.read_text(encoding="utf-8").splitlines()]
    require(messages and messages[-1] == {"reason": "build-finished", "success": True}, "cargo_build_not_completed")
    artifact = one([v for v in messages if v.get("reason") == "compiler-artifact"
                    and v["target"]["name"] == "ticketed_punch" and v["target"]["kind"] == ["test"]
                    and v["profile"]["test"] is True and v.get("executable")], "client_test_binary_missing")
    executable = Path(artifact["executable"]).resolve()
    require(executable.is_file() and executable.is_relative_to(ROOT / "engine/target"), "client_binary_path")
    sys.path.insert(0, str(backend / "tests"))
    from cf_punch_runtime import metadata
    paths = [*ROOT.glob("engine/core/src/**/*.rs"), *ROOT.glob("engine/core/tests/ticketed_punch*.rs"),
             *ROOT.glob("tests/transport/ticketed_punch*.py"), ROOT / "tests/transport/test_ticketed_punch.py",
             ROOT / "tests/transport/TICKETED_PUNCH.md", ROOT / "engine/core/tests/support/control_media.rs",
             ROOT / "tests/media/manager/support.rs", ROOT / "engine/Cargo.lock", ROOT / "engine/Cargo.toml",
             ROOT / "engine/core/Cargo.toml", ROOT / ".github/workflows/engine-control2.yml"]
    return executable, {"oreach_head": git(ROOT, "rev-parse", "HEAD"), "ornova_sha": ORNOVA_SHA,
                        "backend": metadata(backend, binaries), "client_binary_sha256": digest(executable.read_bytes()),
                        "cargo_build_messages_sha256": digest(build_messages.read_bytes()),
                        "oreach_source_sha256": {p.relative_to(ROOT).as_posix(): digest(p.read_bytes()) for p in sorted(paths)}}


def start_cf(runtime, secret, endpoints, cert, key, policy, stack):
    from cf_punch_checks import check_grant
    from cf_punch_runtime import Api
    edge = runtime.root / "cf-edge"
    proxy_port, upstream_port = runtime.port(), runtime.port()
    observer = Observer(proxy_port, upstream_port, cert, key, policy, endpoints, check_grant)
    stack.callback(observer.server_close)
    thread = threading.Thread(target=observer.serve_forever, daemon=True)
    thread.start()
    stack.callback(thread.join, 5)
    stack.callback(observer.shutdown)
    directory = runtime.temp / "cf"
    directory.mkdir(mode=0o700)
    production = json.loads((edge / "wrangler.jsonc").read_text(encoding="utf-8"))
    config = {"name": "oreach-ticketed-client-test", "main": str(edge / "src/index.ts"),
              "compatibility_date": production["compatibility_date"], "compatibility_flags": ["nodejs_compat"],
              "vars": {"PUBLIC_ORIGIN": observer.origin, "REGISTRATION_MODE": "open", "DEPLOYMENT_MODE": "public",
                       "CORS_ORIGINS": "", "PUNCH_ENABLED": "true", "PUNCH_UDP_ENDPOINTS": json.dumps(endpoints)},
              "d1_databases": [{"binding": "DB", "database_name": "oreach-ticketed-client-test",
                                "database_id": "00000000-0000-0000-0000-000000000329",
                                "migrations_dir": str(edge / "migrations")}]}
    config_path = directory / "wrangler.json"
    config_path.write_text(json.dumps(config), encoding="utf-8")
    secret_path = directory / ".dev.vars"
    secret_path.write_text("PUNCH_TICKET_SECRET=" + secret + "\n", encoding="utf-8")
    secret_path.chmod(0o600)
    flags = ["--config", config_path, "--persist-to", directory / "state"]
    runtime.command([*runtime.wrangler, "d1", "migrations", "apply", "DB", "--local", *flags], edge)
    process = runtime.start([*runtime.wrangler, "dev", "--local", *flags, "--ip", "127.0.0.1",
                             "--port", str(upstream_port), "--local-protocol", "https",
                             "--https-cert-path", cert, "--https-key-path", key, "--log-level", "error"], edge)
    api = Api(proxy_port, cert)
    runtime.ready(process, api)
    # 启动重试期间上游未监听不是客户端失败；之后的观察错误必须进入失败报告。
    with observer.lock:
        observer.events.clear()
    return observer, api


def start_capture(runtime, stack):
    capture = runtime.temp / "wire.pcap"
    errors = runtime.temp / "capture.log"
    log = stack.enter_context(errors.open("wb"))
    process = subprocess.Popen(["tcpdump", "-i", "lo", "-y", "EN10MB", "--time-stamp-precision=micro",
                                "--immediate-mode", "-U", "-s", "0", "-w", str(capture), "udp"],
                               env={**os.environ, "LC_ALL": "C"}, stdin=subprocess.DEVNULL,
                               stdout=subprocess.DEVNULL, stderr=log, start_new_session=True)
    runtime.processes.append(process)
    deadline = time.monotonic() + 10
    # 没有 UDP 前 PCAP 头可能仍在 stdio 缓冲中；以 libpcap 开始监听的实际消息为准。
    while "listening on lo, link-type EN10MB" not in errors.read_text(encoding="utf-8"):
        require(process.poll() is None and time.monotonic() < deadline, "capture_start_failed")
        time.sleep(.05)
    return process, capture, errors


def finish_capture(runtime, process, capture, errors):
    process.send_signal(signal.SIGINT)
    require(process.wait(timeout=10) == 0, "capture_failed")
    runtime.stop(process)
    drops = re.findall(r"(\d+) packets dropped by kernel", errors.read_text(encoding="utf-8"))
    require(drops == ["0"], "capture_dropped_packets_or_missing_statistics")
    return read_pcap(capture.read_bytes())


def run_clients(runtime, executable, observer, cert, policy, stack):
    marks = runtime.temp / "engine.jsonl"
    marks.write_text("", encoding="utf-8")
    env = os.environ.copy()
    env.update(OREACH_TEST_URL=observer.origin,
               OREACH_TEST_PIN=digest(ssl.PEM_cert_to_DER_cert(Path(cert).read_text(encoding="utf-8"))),
               OREACH_TEST_FAULT_FILE=str(policy), OREACH_TICKETED_ENGINE_EVENTS=str(marks))
    log_path = runtime.temp / "engine.log"
    log = stack.enter_context(log_path.open("wb"))
    process = subprocess.Popen([str(executable), CASE, "--exact", "--ignored", "--test-threads=1"],
                               cwd=ROOT / "engine", env=env, stdin=subprocess.DEVNULL,
                               stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
    runtime.processes.append(process)
    try:
        code = process.wait(timeout=240)
    finally:
        runtime.stop(process)
    return code, log_path.read_text(encoding="utf-8"), [json.loads(line) for line in marks.read_text(encoding="utf-8").splitlines()]


def main():
    require_cloud()
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--onexus-source", type=Path, required=True)
    parser.add_argument("--build-messages", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    args.output = args.output.resolve()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    report = {"schema_version": 2, "scope": "oreach_ticketed_client_loopback", "status": "running",
              "run_id": os.environ["GITHUB_RUN_ID"], "run_attempt": os.environ["GITHUB_RUN_ATTEMPT"],
              "event_sha": os.environ["GITHUB_SHA"], "source_sha": os.environ.get("OREACH_SOURCE_SHA"),
              "runner_environment": os.environ["RUNNER_ENVIRONMENT"], "repository": os.environ["GITHUB_REPOSITORY"],
              "public_nat_verified": False, "hardware_media_verified": False, "production_feature_enabled": False,
              "phase": "provenance"}

    def save():
        args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    save()
    try:
        backend = args.onexus_source.resolve()
        executable, sources = provenance(backend, backend / "target/release", args.build_messages.resolve())
        report["provenance"] = sources
        from cf_punch_checks import b64
        from cf_punch_runtime import Runtime
        report["phase"] = "runtime_start"
        save()
        with tempfile.TemporaryDirectory(prefix="oreach-ticketed-329-") as temp:
            runtime = Runtime(backend, backend / "target/release", temp)
            observer = None
            try:
                with ExitStack() as stack:
                    public = {"host": "127.0.0.1", "port": runtime.port(udp=True), "transport": "udp"}
                    secret = b64(secrets.token_bytes(32))
                    service = runtime.rust("udp", secret, public)
                    cert, key = service["config"]["tls_cert"], service["config"]["tls_key"]
                    policy = Path(temp) / "fault.json"
                    policy.write_text("{}\n", encoding="utf-8")
                    observer, api = start_cf(runtime, secret, [public], cert, key, policy, stack)
                    initial = api.call("GET", "/v0/capabilities")
                    require(initial["implementation"] == "cf_edge", "cf_issuer_required")
                    # 能力响应来自临时 Worker；不能据此宣称生产部署已启用。
                    report["test_runtime_capabilities"] = {"punch": initial["features"]["punch"],
                                                          "relay": initial["features"]["relay"]}
                    report["phase"] = "actual_client_scenarios"
                    save()
                    capture, path, errors = start_capture(runtime, stack)
                    code, log, checkpoints = run_clients(runtime, executable, observer, cert, policy, stack)
                    report.update(engine_checkpoints=checkpoints, engine_exit_code=code,
                                  engine_diagnostics=summarize_engine_log(log, sources["oreach_source_sha256"]))
                    # 抓包校验失败也必须保留已执行客户端的退出码与去敏失败位置。
                    save()
                    packets = finish_capture(runtime, capture, path, errors)
                    report.update(packets=packets, phase="client_chain_verification")
                    save()
                    test_completed(code, log)
                    runtime.alive()
                    api.call("GET", "/v0/capabilities")
                    with observer.lock:
                        report["http_events"] = list(observer.events)
                    report["verified"] = verify(report["http_events"], packets, checkpoints)
            finally:
                if observer:
                    with observer.lock:
                        report["http_events"] = list(observer.events)
                runtime.close()
                report["cleanup"] = {"remaining_process_groups": len(runtime.processes)}
        report.update(status="passed", phase="complete")
    except BaseException as error:
        report.update(status="failed", error_type=type(error).__name__)
        if isinstance(error, CheckError):
            report["check"] = str(error)
        raise
    finally:
        save()


def interrupted(_signum, _frame):
    raise KeyboardInterrupt()


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, interrupted)
    try:
        main()
    except BaseException as error:
        print(f"ticketed client integration failed ({type(error).__name__}); inspect evidence.json", file=sys.stderr)
        sys.exit(1)
