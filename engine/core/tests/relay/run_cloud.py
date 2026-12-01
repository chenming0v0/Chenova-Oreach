# SPDX-License-Identifier: AGPL-3.0-only
"""在隔离GitHub网络中运行真实Onexus、透明HTTPS故障代理及双Engine。"""
import argparse
import hashlib
import importlib.util
import ipaddress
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

EXPECTED_BACKEND_SHA = "9c4bc8d992998c99af17c0fcadffca99b9d02c54"
RELAY_PUBLIC_IP = "11.87.0.1"
CASES = [
    "relay_approved_media_1400_rolls_past_candidate_window_then_revokes",
    "relay_logout_closes_retained_media_and_releases_credentials",
    "relay_one_side_renewal_cannot_extend_other_media_lease",
]


def build_init_command(onexus_bin, data_dir, https_origin, https_bind):
    """用固定 Onexus revision 支持的参数初始化真实 relay。"""
    return [
        str(onexus_bin),
        "init",
        "--data-dir",
        str(data_dir),
        "--url",
        https_origin,
        "--bind",
        https_bind,
        "--registration",
        "open",
        "--relay-ip",
        RELAY_PUBLIC_IP,
    ]


def fetch_json(url, context):
    with urllib.request.urlopen(url, context=context, timeout=1) as response:
        return json.load(response)


def require_relay_capability(capabilities):
    features = capabilities.get("features") if isinstance(capabilities, dict) else None
    if not isinstance(features, dict) or features.get("relay") is not True:
        raise RuntimeError("固定 Onexus 服务 /v0/capabilities 未明确报告 features.relay=true")


def validate_isolated_runner():
    host_netns = os.environ.get("ONEXUS_HOST_NETNS_ID", "")
    expected_uid = os.environ.get("ONEXUS_EXPECTED_UID", "")
    if not host_netns or not expected_uid.isdecimal():
        raise RuntimeError("缺少宿主 network namespace 或 runner UID 标识")
    current_netns = os.readlink("/proc/self/ns/net")
    if current_netns == host_netns:
        raise RuntimeError("relay harness 未进入独立 network namespace")
    if not hasattr(os, "getuid") or os.getuid() != int(expected_uid):
        raise RuntimeError("relay harness 必须以原 GitHub runner 用户身份运行")
    if os.environ.get("CARGO_NET_OFFLINE") != "true":
        raise RuntimeError("隔离测试阶段必须启用 CARGO_NET_OFFLINE=true")
    for name in ("HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "http_proxy", "https_proxy", "all_proxy"):
        if os.environ.get(name):
            raise RuntimeError(f"隔离测试阶段仍设置外部代理变量：{name}")
    no_proxy = os.environ.get("NO_PROXY", "") + "," + os.environ.get("no_proxy", "")
    if "11.87.0.1" not in no_proxy.split(","):
        raise RuntimeError("NO_PROXY 必须包含合成 TURN 地址 11.87.0.1")

    loopback = subprocess.run(
        ["ip", "-j", "address", "show", "dev", "lo"],
        check=True,
        capture_output=True,
        text=True,
    )
    addresses = json.loads(loopback.stdout)
    relay_address = ipaddress.ip_interface(f"{RELAY_PUBLIC_IP}/32")
    if not any(
        ipaddress.ip_interface(f"{item['local']}/{item['prefixlen']}") == relay_address
        for interface in addresses
        for item in interface.get("addr_info", [])
        if item.get("family") == "inet"
    ):
        raise RuntimeError(f"loopback 未配置 {RELAY_PUBLIC_IP}/32")
    route = subprocess.run(
        ["ip", "-4", "route", "get", RELAY_PUBLIC_IP],
        check=True,
        capture_output=True,
        text=True,
    ).stdout.split()
    if len(route) < 4 or route[:4] != ["local", RELAY_PUBLIC_IP, "dev", "lo"]:
        raise RuntimeError("合成 TURN 地址没有通过 lo 的 local 路由")
    for family in ("-4", "-6"):
        defaults = subprocess.run(
            ["ip", family, "route", "show", "default"],
            check=True,
            capture_output=True,
            text=True,
        ).stdout.strip()
        if defaults:
            raise RuntimeError(f"隔离 network namespace 存在 {family} 默认路由")


def main():
    if (os.environ.get("GITHUB_ACTIONS") != "true" or os.environ.get("RUNNER_ENVIRONMENT") != "github-hosted"
            or os.environ.get("ONEXUS_ISOLATED_NET") != "1"):
        raise SystemExit("仅GitHub托管隔离网络允许运行")
    parser = argparse.ArgumentParser()
    parser.add_argument("--onexus-bin", type=Path, required=True)
    parser.add_argument("--backend-sha", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if not re.fullmatch(r"[0-9a-f]{40}", args.backend_sha) or args.backend_sha != EXPECTED_BACKEND_SHA:
        raise SystemExit(f"Onexus backend SHA 必须精确固定为 {EXPECTED_BACKEND_SHA}")
    args.onexus_bin = args.onexus_bin.resolve()
    args.output = args.output.resolve()
    args.output.mkdir(parents=True, exist_ok=True)
    if not args.onexus_bin.is_file():
        message = f"固定Onexus服务二进制不存在：{args.onexus_bin}"
        (args.output / "results.json").write_text(
            json.dumps({
                "result": "failed",
                "failure_type": "FileNotFoundError",
                "failure_message": message,
                "run_id": os.environ["GITHUB_RUN_ID"],
                "sha": os.environ["GITHUB_SHA"],
                "backend_sha": args.backend_sha,
            }, indent=2) + "\n"
        )
        raise SystemExit(message)
    engine = Path(__file__).resolve().parents[3]
    spec = importlib.util.spec_from_file_location("control216", engine / "ci/control_plane_e2e.py")
    control = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(control)
    report = {
        "result": "running",
        "scenarios": [],
        "media_presented": False,
        "run_id": os.environ["GITHUB_RUN_ID"],
        "sha": os.environ["GITHUB_SHA"],
        "backend_sha": args.backend_sha,
        "onexus_sha256": hashlib.sha256(args.onexus_bin.read_bytes()).hexdigest(),
    }
    try:
        validate_isolated_runner()
        subprocess.run(
            ["cargo", "test", "--offline", "--locked", "-p", "oreach-core", "--lib", "control_plane::relay::tests"],
            cwd=engine,
            check=True,
            timeout=900,
        )
        for name in CASES:
            report["active_scenario"] = name
            scenario = {"name": name, "result": "running"}
            report["scenarios"].append(scenario)
            output = args.output / name
            output.mkdir(exist_ok=True)
            policy = output / "fault.json"
            events = output / "events.jsonl"
            policy.write_text("{}\n")
            events.write_text("")
            with tempfile.TemporaryDirectory(prefix="onexus216-") as temporary:
                directory = Path(temporary) / "server"
                upstream_port, proxy_port = control.free_port(), control.free_port()
                origin = f"https://127.0.0.1:{proxy_port}"
                upstream = f"https://127.0.0.1:{upstream_port}"
                subprocess.run(
                    build_init_command(
                        args.onexus_bin,
                        directory,
                        origin,
                        f"127.0.0.1:{upstream_port}",
                    ),
                    check=True,
                    stdout=subprocess.DEVNULL,
                    timeout=30,
                )
                config = directory / "config.json"
                server_log = (output / "onexus.log").open("w", encoding="utf-8")
                process = subprocess.Popen(
                    [str(args.onexus_bin), "serve", "--config", str(config)],
                    stdout=server_log,
                    stderr=subprocess.STDOUT,
                )
                proxy = None
                try:
                    cert = directory / "tls-cert.pem"
                    context = ssl.create_default_context(cafile=cert)
                    end = time.monotonic() + 15
                    while True:
                        try:
                            health = fetch_json(upstream + "/v0/health", context)
                            if health.get("status") != "ok":
                                raise RuntimeError("Onexus /v0/health 未返回 status=ok")
                            break
                        except OSError:
                            assert process.poll() is None and time.monotonic() < end, "Onexus启动失败"
                            time.sleep(0.1)
                    capabilities = fetch_json(upstream + "/v0/capabilities", context)
                    require_relay_capability(capabilities)
                    proxy = control.FaultProxy(proxy_port, upstream, cert, directory / "tls-key.pem", policy, events)
                    threading.Thread(target=proxy.serve_forever, daemon=True).start()
                    env = os.environ.copy()
                    env.update(OREACH_TEST_URL=origin, OREACH_TEST_PIN=hashlib.sha256(ssl.PEM_cert_to_DER_cert(cert.read_text())).hexdigest(),
                               OREACH_TEST_FAULT_FILE=str(policy), OREACH_TEST_HTTP_EVENTS=str(events))
                    log = output / "test.log"
                    with log.open("w") as stream:
                        command = [
                            "cargo", "test", "--locked", "-p", "oreach-core", "--test", "relay_control_plane", name,
                            "--", "--exact", "--nocapture", "--test-threads=1",
                        ]
                        subprocess.run(
                            command,
                            cwd=engine,
                            env=env,
                            stdout=stream,
                            stderr=subprocess.STDOUT,
                            check=True,
                            timeout=230,
                        )
                    assert re.search(r"test result: ok\. 1 passed; 0 failed; 0 ignored;", log.read_text())
                    scenario["result"] = "passed"
                finally:
                    if proxy:
                        proxy.shutdown()
                        proxy.server_close()
                    control.stop_process(process)
                    server_log.close()
                    if scenario["result"] == "running":
                        scenario["result"] = "failed"
        report["result"] = "passed"
        report.pop("active_scenario", None)
    except BaseException as error:
        report["result"] = "failed"
        if "active_scenario" in report:
            report["scenarios"][-1]["result"] = "failed"
        report["failure_type"] = type(error).__name__
        report["failure_message"] = str(error)
        raise
    finally:
        (args.output / "results.json").write_text(json.dumps(report, indent=2) + "\n")


if __name__ == "__main__":
    main()
