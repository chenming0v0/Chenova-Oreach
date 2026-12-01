# SPDX-License-Identifier: AGPL-3.0-only
"""提取Rust测试失败位置；原始日志、panic正文与线程名不进入公开证据。"""
import re

from ticketed_punch_checks import digest

PANIC_LOCATION = re.compile(
    r"^thread '[^\r\n]*' (?:\(\d+\) )?panicked at ([^\r\n]+):([1-9]\d*):([1-9]\d*):\r?$",
    re.MULTILINE,
)


def summarize_engine_log(log, source_paths):
    paths = {}
    for path in source_paths:
        if path.endswith('.rs'):
            paths[path] = path
            if path.startswith('engine/'):
                paths[path.removeprefix('engine/')] = path
    aliases = sorted(paths, key=len, reverse=True)
    panics = list(PANIC_LOCATION.finditer(log))
    locations = []
    for panic in panics:
        raw_path = panic[1].replace('\\', '/')
        # 只输出来源清单中已有的仓库路径；绝对路径前缀也可能含私密信息。
        path = next((paths[p] for p in aliases if raw_path == p or raw_path.endswith('/' + p)), None)
        if path is not None:
            locations.append({'file': path, 'line': int(panic[2]), 'column': int(panic[3])})
    return {'log_sha256': digest(log), 'panic_count': len(panics), 'panic_locations': locations}
