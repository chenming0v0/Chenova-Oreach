# SPDX-License-Identifier: AGPL-3.0-only
"""在隔离GitHub网络中运行真实Onexus、透明HTTPS故障代理及双Engine。"""
import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import ssl
import subprocess
import tempfile
import threading
import time
import urllib.request

CASES = [
    "relay_approved_media_1400_rolls_past_candidate_window_then_revokes",
    "relay_logout_closes_retained_media_and_releases_credentials",
    "relay_one_side_renewal_cannot_extend_other_media_lease",
]


def main():
    if (os.environ.get("GITHUB_ACTIONS") != "true" or os.environ.get("RUNNER_ENVIRONMENT") != "github-hosted"
            or os.environ.get("ONEXUS_ISOLATED_NET") != "1"):
        raise SystemExit("仅GitHub托管隔离网络允许运行")
    parser = argparse.ArgumentParser()
    parser.add_argument("--onexus-bin", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    args.onexus_bin = args.onexus_bin.resolve()
    args.output = args.output.resolve()
    args.output.mkdir(parents=True, exist_ok=True)
    engine = Path(__file__).resolve().parents[3]
    spec = importlib.util.spec_from_file_location("control87", engine / "ci/control_plane_e2e.py")
    control = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(control)
    report = {"result": "running", "scenarios": [], "media_presented": False, "run_id": os.environ["GITHUB_RUN_ID"],
              "sha": os.environ["GITHUB_SHA"], "onexus_sha256": hashlib.sha256(args.onexus_bin.read_bytes()).hexdigest()}
    try:
        subprocess.run(
            ["cargo", "test", "--locked", "-p", "oreach-core", "--lib", "control_plane::relay::tests"],
            cwd=engine,
            check=True,
            timeout=900,
        )
        subprocess.run(["cargo", "test", "--locked", "-p", "oreach-core", "--test", "relay_control_plane", "--no-run"], cwd=engine, check=True, timeout=900)
        for name in CASES:
            output = args.output / name
            output.mkdir(exist_ok=True)
            policy = output / "fault.json"
            events = output / "events.jsonl"
            policy.write_text("{}\n")
            events.write_text("")
            with tempfile.TemporaryDirectory(prefix="onexus87-") as temporary:
                directory = Path(temporary) / "server"
                upstream_port, proxy_port = control.free_port(), control.free_port()
                origin = f"https://127.0.0.1:{proxy_port}"
                subprocess.run([str(args.onexus_bin), "init", "--data-dir", str(directory), "--url", origin,
                                "--bind", f"127.0.0.1:{upstream_port}", "--registration", "open", "--no-relay"],
                               check=True, stdout=subprocess.DEVNULL, timeout=30)
                config = directory / "config.json"
                value = json.loads(config.read_text())
                value["relay"] = {"enabled": True, "bind": "0.0.0.0:3478", "public_ip": "11.87.0.1", "min_port": 49152,
                                  "max_port": 49279, "bytes_per_second": 4000000, "packets_per_second": 8000}
                config.write_text(json.dumps(value))
                process = subprocess.Popen([str(args.onexus_bin), "serve", "--config", str(config)], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                proxy = None
                try:
                    cert = directory / "tls-cert.pem"
                    context = ssl.create_default_context(cafile=cert)
                    upstream = f"https://127.0.0.1:{upstream_port}"
                    end = time.monotonic() + 15
                    while True:
                        try:
                            with urllib.request.urlopen(upstream + "/v0/health", context=context, timeout=1) as response:
                                assert json.load(response)["status"] == "ok"
                            break
                        except OSError:
                            assert process.poll() is None and time.monotonic() < end, "Onexus启动失败"
                            time.sleep(0.1)
                    proxy = control.FaultProxy(proxy_port, upstream, cert, directory / "tls-key.pem", policy, events)
                    threading.Thread(target=proxy.serve_forever, daemon=True).start()
                    env = os.environ.copy()
                    env.update(OREACH_TEST_URL=origin, OREACH_TEST_PIN=hashlib.sha256(ssl.PEM_cert_to_DER_cert(cert.read_text())).hexdigest(),
                               OREACH_TEST_FAULT_FILE=str(policy), OREACH_TEST_HTTP_EVENTS=str(events))
                    log = output / "test.log"
                    with log.open("w") as stream:
                        subprocess.run(["cargo", "test", "--locked", "-p", "oreach-core", "--test", "relay_control_plane", name,
                                        "--", "--exact", "--nocapture", "--test-threads=1"], cwd=engine, env=env,
                                       stdout=stream, stderr=subprocess.STDOUT, check=True, timeout=230)
                    assert re.search(r"test result: ok\. 1 passed; 0 failed; 0 ignored;", log.read_text())
                    report["scenarios"].append({"name": name, "result": "passed"})
                finally:
                    if proxy:
                        proxy.shutdown()
                        proxy.server_close()
                    control.stop_process(process)
        report["result"] = "passed"
    except BaseException:
        report["result"] = "failed"
        raise
    finally:
        (args.output / "results.json").write_text(json.dumps(report, indent=2) + "\n")


if __name__ == "__main__":
    main()
