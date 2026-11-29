# SPDX-License-Identifier: AGPL-3.0-only
"""GitHub专用：启动两个真实Onexus HTTPS实例并运行双Engine集成用例。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import socket
import ssl
import subprocess
import tempfile
import time
import urllib.request


def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--onexus-bin", type=Path, required=True)
    parser.add_argument("--engine", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if (os.environ.get("GITHUB_ACTIONS") != "true" or os.environ.get("CI") != "true"
            or os.environ.get("RUNNER_ENVIRONMENT") != "github-hosted"):
        raise SystemExit("真实运行只允许GitHub Actions；本机请运行control_plane_static.py")
    binary = args.onexus_bin.resolve()
    assert binary.is_file(), "需要已经云端编译的onexus-server"
    args.output.mkdir(parents=True, exist_ok=True)
    env = os.environ.copy()
    processes = []
    started = time.monotonic()
    with tempfile.TemporaryDirectory(prefix="oreach-control49-") as temporary:
        try:
            for suffix in ("", "_B"):
                directory = Path(temporary) / ("server" + suffix)
                port = free_port()
                url = f"https://127.0.0.1:{port}"
                subprocess.run([str(binary), "init", "--data-dir", str(directory), "--url", url,
                                "--bind", f"127.0.0.1:{port}", "--registration", "open"],
                               check=True, stdout=subprocess.DEVNULL, timeout=30)
                cert = (directory / "tls-cert.pem").read_text(encoding="utf-8")
                pin = hashlib.sha256(ssl.PEM_cert_to_DER_cert(cert)).hexdigest()
                process = subprocess.Popen([str(binary), "serve", "--config", str(directory / "config.json")],
                                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                processes.append(process)
                context = ssl.create_default_context(cadata=cert)
                ready = time.monotonic() + 15
                while True:
                    try:
                        with urllib.request.urlopen(url + "/v0/health", context=context, timeout=1) as response:
                            assert json.load(response)["status"] == "ok"
                        break
                    except (OSError, ValueError):
                        if time.monotonic() >= ready or process.poll() is not None:
                            raise RuntimeError("真实HTTPS后端启动失败") from None
                        time.sleep(0.1)
                env["OREACH_TEST_URL" + suffix] = url
                env["OREACH_TEST_PIN" + suffix] = pin
            command = ["cargo", "test", "--locked", "-p", "oreach-core", "--test", "control_plane_e2e",
                       "--test", "control_plane_media", "--", "--ignored", "--test-threads=1"]
            with (args.output / "control-plane-test.log").open("w", encoding="utf-8") as log:
                subprocess.run(command, cwd=args.engine, env=env, stdout=log, stderr=subprocess.STDOUT,
                               check=True, timeout=600)
            report = {"result": "passed", "https_instances": 2, "engine_instances_per_scenario": 2, "scenarios": 5,
                      "registration_signature": True, "approval_and_rejection": True,
                      "lease_renewal_without_consent_extension": True, "approval_retry": True,
                      "mtls_and_bidirectional_probe": True, "revocation": True,
                      "profile_isolation": True, "media_explicit_grant_and_approval": True,
                      "media_offer_control_frame": True, "media_unique_readers_streams_datagrams": True,
                      "media_close_revoke_logout_expiry": True, "diagnostic_upgrade_rejected": True,
                      "media_presented": False, "input_feedback_verified": False,
                      "media_backend": "controlled offer/route fixture; real HTTPS and QUIC", "seconds": time.monotonic() - started,
                      "run_id": os.environ["GITHUB_RUN_ID"], "sha": os.environ["GITHUB_SHA"]}
            (args.output / "control-plane-results.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        finally:
            for process in processes:
                process.terminate()
            for process in processes:
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait(timeout=5)


if __name__ == "__main__":
    main()
