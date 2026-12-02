# SPDX-License-Identifier: AGPL-3.0-only
"""将普通Engine测试结果与专用夹具证据绑定到同一次云端运行。"""
import ast
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import zlib

ROOT = Path(__file__).resolve().parents[3]
CORE_TARGETS = [
    "backend_https",
    "control_plane_e2e",
    "control_plane_media",
    "control_plane_media_lease",
    "control_plane_tailscale",
    "coordination",
    "media_manager_lifecycle",
    "media_manager_pairing",
    "media_stream_change",
    "media_stream_wire",
    "probe_timeout",
    "routes",
    "tailnet_media_consent",
    "tailnet_media_control",
    "tailnet_media_faults",
    "tailnet_media_transport",
]
TEST_LINE = re.compile(r"^test ([\w:]+) \.\.\. (ok|ignored(?:,.*)?|FAILED(?:,.*)?)$", re.M)
RUST_TEST = re.compile(
    r"(?m)^\s*#\[test\]\s*((?:#\[[^\]]+\]\s*)*)fn\s+(\w+)\s*\("
)


def require(condition, detail):
    if not condition:
        raise ValueError(detail)


def rust_tests(path):
    source = (ROOT / path).read_text(encoding="utf-8")
    return {
        name: "ignored" if "#[ignore" in attributes else "ok"
        for attributes, name in RUST_TEST.findall(source)
    }


def python_tests(path):
    tree = ast.parse((ROOT / path).read_text(encoding="utf-8"))
    return sorted(
        node.name
        for node in ast.walk(tree)
        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef))
        and node.name.startswith("test_")
    )


def rows(path):
    return [(name.split("::")[-1], result.split(",", 1)[0]) for name, result in TEST_LINE.findall(path.read_text(encoding="utf-8"))]


def verify_rust_methods(log, files, expected_count=None):
    expected = {}
    for path in files:
        overlap = expected.keys() & rust_tests(path).keys()
        require(not overlap, f"Rust测试名重复：{sorted(overlap)}")
        expected.update(rust_tests(path))
    actual = [row for row in rows(log) if row[0] in expected]
    require(len(actual) == len(expected), f"{log.name}缺少或重复测试方法：期望{len(expected)}，实际{len(actual)}")
    observed = dict(actual)
    require(len(observed) == len(actual), f"{log.name}出现重复方法")
    require(observed == expected, f"{log.name}方法状态不符：{observed}")
    if expected_count is not None:
        require(len(expected) == expected_count, f"源码方法数不符：{files}，实际{len(expected)}")
    return {
        "passed": sum(result == "ok" for result in observed.values()),
        "ignored": sum(result == "ignored" for result in observed.values()),
        "failed": sum(result not in ("ok", "ignored") for result in observed.values()),
        "methods": [{"name": name, "result": observed[name]} for name in sorted(observed)],
    }


def sha256(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def artifact_record(path):
    data = path.read_bytes()
    return {
        "path": path.name,
        "size_bytes": len(data),
        "sha256": hashlib.sha256(data).hexdigest(),
        "crc32": f"{zlib.crc32(data) & 0xffffffff:08x}",
    }


def verify_workflow_scope():
    ordinary = (ROOT / ".github/workflows/engine-control2.yml").read_text(encoding="utf-8")
    dedicated = (ROOT / ".github/workflows/engine-stream-fixtures-control2.yml").read_text(encoding="utf-8")
    require("OREACH_MEDIA_CLOUD_ACK: hosted-runner" in ordinary and
            "OREACH_MEDIA_CLOUD_ACK: hosted-runner" in dedicated,
            "缺少普通Engine云端媒体contract要求的既有环境标记")
    for name, text in (("ordinary", ordinary), ("dedicated", dedicated)):
        match = re.search(r"core_test_targets=\((.*?)\)", text, re.S)
        require(match, f"{name}工作流缺少core target清单")
        actual = re.findall(r"--test\s+(\S+)", match.group(1))
        require(actual == CORE_TARGETS, f"{name}工作流core target清单发生偏移")
        require(
            "cargo +1.100.1 test --locked --workspace --all-targets --exclude oreach-core --exclude oreach-media-client --exclude oreach-windows-media"
            in text,
            f"{name}工作流缺少普通workspace入口",
        )
        require(
            'cargo +1.100.1 test --locked -p oreach-core --lib "${core_test_targets[@]}"'
            in text,
            f"{name}工作流缺少普通core命令",
        )
        require(
            "cargo +1.100.1 test --locked -p oreach-media-client -p oreach-windows-media --lib"
            in text,
            f"{name}工作流缺少普通媒体库命令",
        )
    require("branches: [codex/engine-stream-fixtures]" in dedicated, "push范围超出专用分支")
    require(dedicated.count("working-directory: .") >= 2,
            "checkout前的分支门禁必须在仓库根目录启动")
    require(
        '[[ "$REF" == codex/engine-stream-fixtures || "$REF" == dev ]]' in dedicated,
        "手动入口分支策略超出授权范围",
    )
    require("runs-on: ubuntu-24.04" in dedicated and "runs-on: windows-2022" in dedicated,
            "缺少GitHub hosted Linux/Windows runner")
    require("rustup toolchain install 1.100.1" in dedicated, "Rust固定工具链缺失")
    require(
        "cargo +1.100.1 clippy --locked --workspace --all-targets -- -D warnings" in dedicated,
        "普通Engine Clippy门禁未复用",
    )
    require(
        "cargo +1.100.1 clippy --locked -p oreach-core --all-targets -- --no-deps -D warnings" in dedicated,
        "缺少worker改动所在core目标的独立Clippy结果",
    )


def verify_worker_endpoints(log, platform):
    expected = rust_tests("engine/core/src/media_manager/worker_tests.rs")
    platform_test = (
        "windows_client_and_host_bind_all_six_channels_together"
        if platform == "windows"
        else "non_windows_client_keeps_original_loopback_endpoint"
    )
    excluded_test = (
        "non_windows_client_keeps_original_loopback_endpoint"
        if platform == "windows"
        else "windows_client_and_host_bind_all_six_channels_together"
    )
    expected.pop(excluded_test)
    actual = [row for row in rows(log) if row[0] in expected or row[0] == excluded_test]
    observed = dict(actual)
    require(len(observed) == len(actual), "worker端点测试出现重复")
    require(observed == expected, f"{platform} worker端点方法状态不符：{observed}")
    require(len(expected) == 2 and expected[platform_test] == "ok",
            f"{platform} worker端点绑定测试没有通过")
    return {
        "passed": sum(result == "ok" for result in observed.values()),
        "ignored": sum(result == "ignored" for result in observed.values()),
        "failed": sum(result not in ("ok", "ignored") for result in observed.values()),
        "methods": [{"name": name, "result": observed[name]} for name in sorted(observed)],
    }


def verify_linux(output, result):
    log = output / "engine-tests.log"
    require(log.is_file(), "普通Engine入口日志缺失")
    result["stream_contract"] = verify_rust_methods(log, ["engine/media-api/tests/stream_v2.rs"], 8)
    result["manager_lifecycle"] = verify_rust_methods(
        log,
        ["tests/media/manager/lifecycle.rs", "tests/media/manager/pairing.rs"],
        4,
    )
    result["stream_manager"] = verify_rust_methods(
        log,
        ["tests/media/manager/stream_change.rs", "tests/media/manager/stream_wire.rs"],
        19,
    )
    require(result["stream_manager"]["passed"] == 18 and result["stream_manager"]["ignored"] == 1,
            "普通Engine流管理结果应为18通过、真实tsnet用例1忽略")
    worker = verify_worker_endpoints(log, "linux")
    require(worker["passed"] == 2 and worker["ignored"] == 0, "Engine worker端点单测未完整执行")
    result["worker_endpoints"] = worker
    core_clippy_path = output / "core-clippy.log"
    workspace_clippy_path = output / "clippy.log"
    result["clippy"] = {}
    if core_clippy_path.is_file():
        core_clippy = core_clippy_path.read_text(encoding="utf-8")
        result["clippy"]["oreach_core"] = {
            "status": "passed" if "Finished `dev` profile" in core_clippy else "failed",
            "sha256": sha256(core_clippy_path),
        }
    else:
        result["clippy"]["oreach_core"] = {"status": "missing"}
    if workspace_clippy_path.is_file():
        workspace_clippy = workspace_clippy_path.read_text(encoding="utf-8")
        workspace_errors = [
            line.removeprefix("error: ")
            for line in workspace_clippy.splitlines()
            if line.startswith("error: ") and not line.startswith("error: could not compile")
        ]
        result["clippy"]["workspace"] = {
            "status": "passed" if "Finished `dev` profile" in workspace_clippy else "failed",
            "sha256": sha256(workspace_clippy_path),
            "diagnostics": workspace_errors,
        }
    else:
        result["clippy"]["workspace"] = {"status": "missing"}

    ack_log = output / "ack.log"
    writer_log = output / "ack-writer.log"
    verifier_log = output / "ack-verifier.log"
    require(all(path.is_file() for path in (ack_log, writer_log, verifier_log)), "ACK证据日志不完整")
    result["ack_integration"] = verify_rust_methods(
        ack_log, ["tests/media/manager/stream_ack_evidence.rs"], 4
    )
    result["ack_writer"] = verify_rust_methods(
        writer_log,
        ["tests/media/manager/stream_ack_writer.rs"],
        2,
    )
    python_expected = python_tests("tests/media/windows-host/test_stream_change_evidence.py")
    python_actual = re.findall(r"^(test_\w+) \(.*\) \.\.\. ok$", verifier_log.read_text(encoding="utf-8"), re.M)
    require(sorted(python_actual) == python_expected and len(python_actual) == 27,
            "Python ACK证据mock回归缺方法、重复或失败")
    require(re.search(r"^OK$", verifier_log.read_text(encoding="utf-8"), re.M),
            "Python ACK证据mock回归没有OK结果")
    result["ack_verifier"] = {"passed": len(python_actual), "ignored": 0, "failed": 0,
                               "methods": python_actual}

    ack_directory = output / "ack"
    captures = sorted(ack_directory.glob("ack-*.jsonl"))
    require(len(captures) == 2, "真实认证ACK必须保留两份封存文件")
    sys.path.insert(0, str(ROOT / "tests/media/windows-host"))
    from stream_change_evidence import read_ack_capture

    checked = []
    count = 0
    for path in captures:
        envelopes = read_ack_capture(path, result["source_sha"], result["run_id"], result["run_attempt"])
        count += len(envelopes)
        sent = path.with_suffix(".sent.bin")
        if sent.exists():
            rows_json = [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()]
            require(len(envelopes) == 1 and
                    base64.b64decode(rows_json[1]["raw_body_base64"], validate=True) == sent.read_bytes(),
                    "QUIC发送端与认证reader接收的原始ACK字节不一致")
    require(count == 3, f"认证ACK数量应为3，实际{count}")
    for path in sorted(p for p in ack_directory.iterdir() if p.is_file()):
        checked.append(artifact_record(path))
    require(not (output / "default-disabled").exists(), "默认关闭ACK测试意外创建目录")
    fault_path = output / "ack-writer-faults/queue-overflow.closed.json"
    fault = json.loads(fault_path.read_text(encoding="utf-8"))
    require(fault["status"] == "failed" and fault["dropped"] == 2 and fault["summary"]["count"] == 1,
            "writer队列溢出的失败封存不符")
    checked.append(artifact_record(fault_path))
    checked.append(artifact_record(output / "ack-writer-faults/queue-overflow.jsonl"))
    result["ack_artifacts"] = {"captures": 2, "received_ack": count, "files": checked}
    if result["clippy"]["oreach_core"]["status"] != "passed":
        raise ValueError("oreach-core Clippy门禁未通过")
    if result["clippy"]["workspace"]["status"] != "passed":
        raise ValueError("全工作区Clippy存在写集外错误，已保留完整诊断")


def verify_windows(output, result):
    log = output / "engine-tests.log"
    require(log.is_file(), "Windows普通Engine入口日志缺失")
    result["stream_contract"] = verify_rust_methods(log, ["engine/media-api/tests/stream_v2.rs"], 8)
    result["manager_lifecycle"] = verify_rust_methods(
        log, ["tests/media/manager/lifecycle.rs", "tests/media/manager/pairing.rs"], 4
    )
    result["stream_manager"] = verify_rust_methods(
        log,
        ["tests/media/manager/stream_change.rs", "tests/media/manager/stream_wire.rs"],
        19,
    )
    require(result["stream_manager"]["passed"] == 18 and result["stream_manager"]["ignored"] == 1,
            "Windows流管理结果应为18通过、真实tsnet用例1忽略")
    worker = verify_worker_endpoints(log, "windows")
    names = {item["name"] for item in worker["methods"]}
    require("windows_client_and_host_bind_all_six_channels_together" in names and worker["passed"] == 2,
            "Windows两端点六通道绑定测试未真实通过")
    result["worker_endpoints"] = worker


def main(output):
    output.mkdir(parents=True, exist_ok=True)
    result = {
        "kind": "ordinary_engine_parallel_fixtures",
        "platform": os.environ.get("PLATFORM"),
        "source_sha": os.environ.get("GITHUB_SHA"),
        "run_id": os.environ.get("GITHUB_RUN_ID"),
        "run_attempt": os.environ.get("GITHUB_RUN_ATTEMPT"),
        "status": "failed",
    }
    try:
        require(result["platform"] in ("linux", "windows"), "平台标识无效")
        require(os.environ.get("GITHUB_ACTIONS") == "true" and
                os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted",
                "必须由真正GitHub hosted runner产生")
        head = subprocess.check_output(["git", "-C", str(ROOT), "rev-parse", "HEAD"], text=True).strip()
        require(head == result["source_sha"], "源码HEAD与GitHub运行SHA不一致")
        require(not subprocess.check_output(
            ["git", "-C", str(ROOT), "status", "--porcelain", "--untracked-files=no"], text=True
        ).strip(), "运行中的受控源码有未提交改动")
        verify_workflow_scope()
        paths = [
            ".github/workflows/engine-control2.yml",
            ".github/workflows/engine-stream-fixtures-control2.yml",
            "engine/Cargo.toml",
            "engine/Cargo.lock",
            "engine/core/Cargo.toml",
            "engine/media-api/tests/stream_v2.rs",
            "engine/core/src/media_manager/operations.rs",
            "engine/core/src/media_manager/state.rs",
            "engine/core/src/media_manager/worker.rs",
            "engine/core/src/media_manager/worker_tests.rs",
            "tests/media/manager/lifecycle.rs",
            "tests/media/manager/pairing.rs",
            "tests/media/manager/stream_change.rs",
            "tests/media/manager/stream_wire.rs",
            "tests/media/manager/stream_support.rs",
            "tests/media/manager/stream_ack_evidence.rs",
            "tests/media/manager/stream_ack_writer.rs",
            "tests/media/manager/cloud_engine_fixtures.py",
            "tests/media/windows-host/stream_change_evidence.py",
            "tests/media/windows-host/test_stream_change_evidence.py",
        ]
        result["sources"] = {path: sha256(ROOT / path) for path in paths}
        output = output.resolve()
        if result["platform"] == "linux":
            verify_linux(output, result)
        else:
            verify_windows(output, result)
        result["status"] = "passed"
    except Exception as error:
        result["error"] = f"{type(error).__name__}: {error}"
    report = output / "evidence.json"
    report.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(result, ensure_ascii=False))
    return 0 if result["status"] == "passed" else 1


if __name__ == "__main__":
    raise SystemExit(main(Path(sys.argv[1])))
