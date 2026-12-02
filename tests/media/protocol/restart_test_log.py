# SPDX-License-Identifier: AGPL-3.0-only
"""解析串行 libtest 的原生输出穿插日志，逐目标和逐方法核对执行结果。"""
from pathlib import Path
import re


def test_summary(log: Path, required: set[str]) -> dict:
    """调用方固定 --test-threads=1；原生日志可以拆开方法前缀与最终状态。"""
    def reject():
        raise ValueError(f'{log.name}逐项测试/数量/零失败忽略/过滤数不匹配')

    passed = set()
    suite_size = None
    suite_passed = 0
    pending = None
    suites = 0
    if not required:
        reject()
    for line in log.read_text(encoding='utf-8').splitlines():
        running = re.fullmatch(r'running (\d+) tests?', line)
        if running:
            if suite_size is not None:
                reject()
            suite_size = int(running[1])
            suite_passed = 0
            continue
        if line.startswith('test result:'):
            summary = re.fullmatch(
                r'test result: ok\. (\d+) passed; 0 failed; 0 ignored; 0 measured; '
                r'0 filtered out; finished in [0-9.]+s', line)
            if (summary is None or suite_size is None or pending is not None
                    or int(summary[1]) != suite_size or suite_passed != suite_size):
                reject()
            suites += 1
            suite_size = None
            continue
        method = re.fullmatch(r'test ([\w:]+) \.\.\. (.*)', line)
        if method:
            name, tail = method.groups()
            if (suite_size is None or pending is not None or name not in required
                    or name in passed or suite_passed >= suite_size):
                reject()
            pending = name
            # SDL/FFmpeg 直接写入进程流，首条日志可能紧跟 libtest 的方法前缀。
            line = tail
        elif line.startswith('test '):
            reject()
        if line == 'ok':
            if pending is None or suite_size is None:
                reject()
            passed.add(pending)
            suite_passed += 1
            pending = None
        elif line == 'FAILED' or re.fullmatch(r'ignored(?:,.*)?', line):
            reject()
    if suite_size is not None or pending is not None or not suites or passed != required:
        reject()
    return {'passed': len(passed), 'ignored': 0, 'filtered': 0, 'tests': sorted(passed)}
