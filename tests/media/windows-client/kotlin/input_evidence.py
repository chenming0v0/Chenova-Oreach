# SPDX-License-Identifier: AGPL-3.0-only
"""真实桌面输入源码与JUnit结果的严格证据核验。"""
from __future__ import annotations

import hashlib
import re
import xml.etree.ElementTree as ET
from pathlib import Path

MODULE = Path("tests/media/windows-client/kotlin")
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
INPUT_CLASSES = {CLASS_PREFIX + name for name in METHODS}


def require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def digest(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def verify_log(text: str, exit_code: int) -> None:
    require(exit_code == 0, f"Gradle命令退出码：{exit_code}")
    require("BUILD SUCCESSFUL" in text and "BUILD FAILED" not in text, "Gradle未成功")
    for task in ("compileKotlin", "compileTestKotlin", "test"):
        states = re.findall(rf"^> Task :{task}(?: ([^\n]*))?$", text, re.MULTILINE)
        require(states == [""], f"任务未实际执行或重复：{task} {states}")


def verify_xml(directory: Path) -> list[dict]:
    files = sorted(directory.glob("TEST-*.xml"))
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
            require(key not in seen, f"重复JUnit方法：{key}")
            require(not any(case.find(tag) is not None for tag in ("failure", "error", "skipped")), f"方法未通过：{key}")
            require(suite.attrib["name"] == key[0], "JUnit类名与suite不一致")
            seen.add(key)
            results.append({"class": key[0], "method": key[1], "seconds": float(case.attrib["time"]),
                            "xml": path.name, "xml_sha256": digest(path), "status": "passed"})
    missing = INPUT_CLASSES - {name for name, _ in seen}
    require(not missing, f"缺少实际执行的输入测试类：{sorted(missing)}")
    seen_methods = {(cls.removeprefix(CLASS_PREFIX), method) for cls, method in seen}
    missing_methods = {(cls, method) for cls, methods in METHODS.items() for method in methods} - seen_methods
    require(not missing_methods, f"缺少实际执行的输入测试方法：{sorted(missing_methods)}")
    return sorted(results, key=lambda row: (row["class"], row["method"]))
