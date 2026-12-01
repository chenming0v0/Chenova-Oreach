# SPDX-License-Identifier: AGPL-3.0-only
"""真实控制面场景的日志计数门槛与去敏失败位置。"""
import hashlib
import re


SUMMARY = re.compile(
    r"^test result: (ok|FAILED)\. (\d+) passed; (\d+) failed; (\d+) ignored; "
    r"(\d+) measured; (\d+) filtered out;", re.MULTILINE,
)
PANIC = re.compile(
    r"^thread '[^\r\n]*' (?:\(\d+\) )?panicked at ([^\r\n]+):([1-9]\d*):([1-9]\d*):\r?$",
    re.MULTILINE,
)


def inspect_test_log(path, target, name, exit_code):
    data = path.read_bytes()
    text = data.decode("utf-8", errors="replace")
    summaries = SUMMARY.findall(text)
    panics = list(PANIC.finditer(text))
    source = f"core/tests/{target}.rs"
    locations = []
    for panic in panics:
        actual = panic[1].replace("\\", "/")
        # 只输出当前测试入口的仓库路径，不输出线程名、绝对路径或panic正文。
        if actual == source or actual.endswith("/" + source):
            locations.append({"file": "engine/" + source,
                              "line": int(panic[2]), "column": int(panic[3])})
    started = re.findall(r"^test ([a-zA-Z0-9_:]+) \.\.\.", text, re.MULTILINE)
    if exit_code is None:
        check = "engine_test_incomplete"
    elif exit_code != 0:
        check = "engine_test_failed"
    elif re.findall(r"^running (\d+) tests?\r?$", text, re.MULTILINE) != ["1"]:
        check = "engine_exact_test_count"
    elif len(summaries) != 1 or summaries[0][:5] != ("ok", "1", "0", "0", "0"):
        check = "engine_exact_test_count"
    elif started != [name]:
        check = "engine_exact_test_name"
    elif panics:
        check = "engine_test_panicked"
    else:
        check = "passed"
    return {"engine_exit_code": exit_code, "check": check,
            "log_sha256": hashlib.sha256(data).hexdigest(),
            "panic_count": len(panics), "panic_locations": locations}
