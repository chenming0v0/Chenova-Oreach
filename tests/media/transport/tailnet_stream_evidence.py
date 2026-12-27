# SPDX-License-Identifier: AGPL-3.0-only
"""检查双节点串流实际执行的方法和撤销阶段。"""
from __future__ import annotations

import re

TAILNET_METHOD = 'tailnet_server_first_profile_and_revocation_at_stream_stages'
STAGES = [1, 9, 2, 3, 4, 5, 6, 7, 8]


def verify_log(target: str, output: str, required: set[str],
               filtered: int | None = 0) -> dict:
    methods = re.findall(r'^test (\S+) \.\.\. (.+)$', output, re.M)
    if sorted(methods) != sorted((name, 'ok') for name in required):
        raise ValueError(f'{target}实际方法缺失、重复、多出或未通过')
    summaries = re.findall(
        r'^test result: ok\. (\d+) passed; (\d+) failed; (\d+) ignored; '
        r'(\d+) measured; (\d+) filtered out; finished in [\d.]+s$', output, re.M)
    if len(summaries) != 1:
        raise ValueError(f'{target}必须有唯一完整成功汇总')
    passed, failed, ignored, measured, actual_filtered = map(int, summaries[0])
    if (passed, failed, ignored, measured) != (len(required), 0, 0, 0):
        raise ValueError(f'{target}测试数量或门禁不符')
    if filtered is not None and actual_filtered != filtered:
        raise ValueError(f'{target}过滤数量不符')
    if re.findall(r'^running (\d+) tests?$', output, re.M) != [str(len(required))]:
        raise ValueError(f'{target}实际启动数量不符')
    if re.search(r'^test result: FAILED|^error:|^thread .*panicked', output, re.M):
        raise ValueError(f'{target}含实际失败')
    return {'passed': passed, 'failed': failed, 'ignored': ignored,
            'filtered': actual_filtered, 'methods': sorted(required),
            'log_bytes': len(output.encode('utf-8'))}


def verify_stages(output: str) -> list[int]:
    events = re.findall(r'^tailnet_stream_stage=(\d+) (\S+)$', output, re.M)
    expected = [(str(stage), event) for stage in STAGES
                for event in ['started', 'revoked_and_joined']]
    if events != expected:
        raise ValueError('双tsnet实际九阶段开始、撤销及join证据缺失或顺序不符')
    return STAGES.copy()
