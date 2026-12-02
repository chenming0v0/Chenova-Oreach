# SPDX-License-Identifier: AGPL-3.0-only
"""真实桌面输入源码与JUnit结果的严格证据核验。"""
from __future__ import annotations

import hashlib
import re
import subprocess
import xml.etree.ElementTree as ET
from pathlib import Path

MODULE = Path("tests/media/windows-client/kotlin")
PACKAGE = "io/github/chenming0v0/oreach"
CLIENT = Path(f"desktopApp/src/main/kotlin/{PACKAGE}/desktop/media/client")
DOMAIN = Path(f"app/src/commonMain/kotlin/{PACKAGE}/domain")
ENGINE = Path(f"app/src/commonMain/kotlin/{PACKAGE}/EnginePort.kt")
TEST_ROOT = Path(f"desktopApp/src/test/kotlin/{PACKAGE}/desktop/media/client")
CLASS_PREFIX = "io.github.chenming0v0.oreach.desktop.media.client."
METHODS = {
    "DesktopInputQueueTest": {
        "drainAndReleaseClosesEnqueueWithoutPriorStopCall",
        "failedSendStillReleasesOriginalTargetOnDrain",
        "legacyQueueKeepsCoalescingBatchLimitAndFinalRelease",
        "pauseWaitsForInFlightBatchAndRejectsAlreadyQueuedInput",
        "queuedInputCannotCrossPauseAndResumeAndFreshBatchSurvives",
        "queuedReleaseAllCannotCrossEpochButStopStillReleases",
        "retiredTargetDropsPendingInputWithoutReportingFailure",
        "stopDuringPauseReleasesWithoutReopeningRetiredInput",
    },
    "DesktopInputMapperTest": {
        "legacyMapperPreservesUnicodeChunksAndFinalRelease",
        "resumedEpochAllowsHeldKeyAndDropsPausedKey",
        "systemKeyCaptureKeepsWinAndAltCombosButNotSas",
        "textModeSendsImeTextWithoutDuplicateVirtualKey",
    },
}


def require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def git(root: Path, *args: str) -> str:
    return subprocess.check_output(["git", *args], cwd=root, text=True, encoding="utf-8").strip()


def digest(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def expected_sources(root: Path) -> dict[str, list[str]]:
    main = [p.relative_to(root).as_posix() for folder in (CLIENT, DOMAIN)
            for p in (root / folder).rglob("*.kt")]
    main.append(ENGINE.as_posix())
    tests = [(TEST_ROOT / f"{name}.kt").as_posix() for name in METHODS]
    for name, methods in METHODS.items():
        text = (root / TEST_ROOT / f"{name}.kt").read_text(encoding="utf-8")
        found = re.findall(r"@Test\s+fun\s+(\w+)\s*\(", text)
        require(len(found) == len(methods) and set(found) == methods, f"正式测试方法变化：{name}")
    return {"main": sorted(main), "test": sorted(tests)}


def source_records(root: Path, sources: dict[str, list[str]]) -> list[dict]:
    build_files = [MODULE / "build.gradle.kts", MODULE / "settings.gradle.kts",
                   MODULE / "cloud_run.py", MODULE / "input_evidence.py",
                   Path(".github/workflows/desktop-input-kotlin-control2.yml"),
                   Path("gradlew"), Path("gradle/wrapper/gradle-wrapper.jar"),
                   Path("gradle/wrapper/gradle-wrapper.properties")]
    groups = dict(sources, build=[p.as_posix() for p in build_files])
    records = []
    for role, paths in groups.items():
        for path in paths:
            data = (root / path).read_bytes()
            blob = hashlib.sha1(b"blob " + str(len(data)).encode() + b"\0" + data).hexdigest()
            require(blob == git(root, "rev-parse", f"HEAD:{path}"), f"源码与提交不一致：{path}")
            records.append({"role": role, "path": path, "git_blob": blob,
                            "sha256": hashlib.sha256(data).hexdigest(), "bytes": len(data)})
    return records


def verify_manifests(directory: Path, sources: dict[str, list[str]]) -> None:
    for role, paths in sources.items():
        actual = (directory / f"{role}.txt").read_text(encoding="utf-8").splitlines()
        require(sorted(actual) == paths, f"Gradle实际{role}源码清单不一致")


def verify_log(text: str, exit_code: int) -> None:
    require(exit_code == 0, f"Gradle命令退出码：{exit_code}")
    require("BUILD SUCCESSFUL" in text and "BUILD FAILED" not in text, "Gradle未成功")
    for task in ("compileKotlin", "compileTestKotlin", "test"):
        states = re.findall(rf"^> Task :{task}(?: ([^\n]*))?$", text, re.MULTILINE)
        require(states == [""], f"任务未实际执行或重复：{task} {states}")


def verify_xml(directory: Path) -> list[dict]:
    expected = {(CLASS_PREFIX + name, method) for name, methods in METHODS.items() for method in methods}
    files = sorted(directory.glob("TEST-*.xml"))
    require(len(files) == len(METHODS), "JUnit XML文件数量不是2")
    seen = set()
    results = []
    for path in files:
        suite = ET.parse(path).getroot()
        require(suite.tag == "testsuite", f"无效JUnit suite：{path.name}")
        cases = suite.findall("testcase")
        require(int(suite.attrib["tests"]) == len(cases), "JUnit计数与实际方法不一致")
        for field in ("failures", "errors", "skipped"):
            require(int(suite.attrib[field]) == 0, f"JUnit {field}非零：{path.name}")
        for case in cases:
            key = (case.attrib["classname"], case.attrib["name"])
            require(key in expected and key not in seen, f"额外或重复JUnit方法：{key}")
            require(not any(case.find(tag) is not None for tag in ("failure", "error", "skipped")), f"方法未通过：{key}")
            require(suite.attrib["name"] == key[0], "JUnit类名与suite不一致")
            seen.add(key)
            results.append({"class": key[0], "method": key[1], "seconds": float(case.attrib["time"]),
                            "xml": path.name, "xml_sha256": digest(path), "status": "passed"})
    require(seen == expected, f"缺少JUnit方法：{sorted(expected - seen)}")
    return sorted(results, key=lambda row: (row["class"], row["method"]))
