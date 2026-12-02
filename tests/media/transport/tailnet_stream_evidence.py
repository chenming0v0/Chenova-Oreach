# SPDX-License-Identifier: AGPL-3.0-only
"""双 tsnet 流控制的纯日志及源码证据校验；不启动进程或网络。"""
from __future__ import annotations

import hashlib
from pathlib import Path
import re

TAILNET_METHOD = 'tailnet_server_first_profile_and_revocation_at_stream_stages'
WIRE_METHODS = {
    'features_are_frozen_and_changed_hello_closes_authenticated_session',
    'legacy_change_sends_zero_bytes_and_missing_adapters_keep_stream',
    'strict_envelopes_ignore_stale_identity_phase_and_reject_invalid_fields',
}
STAGES = [1, 9, 2, 3, 4, 5, 6, 7, 8]
SOURCE_PATHS = (
    'engine/Cargo.toml', 'engine/Cargo.lock',
    'engine/core', 'engine/media-api', 'engine/media-transport',
    'engine/tunnel', 'engine/mini-backend', 'engine/native/tsnet',
    'tests/media/manager', 'tests/media/transport',
    '.github/workflows/stream-tailnet-control2.yml',
)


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
            'log_sha256': hashlib.sha256(output.encode('utf-8')).hexdigest()}


def verify_stages(output: str) -> list[int]:
    events = re.findall(r'^tailnet_stream_stage=(\d+) (\S+)$', output, re.M)
    expected = [(str(stage), event) for stage in STAGES
                for event in ['started', 'revoked_and_joined']]
    if events != expected:
        raise ValueError('双tsnet实际九阶段开始、撤销及join证据缺失或顺序不符')
    return STAGES.copy()


def verify_wire_source(source: str) -> None:
    methods = re.findall(r'#\[test\]\s*(?:#\[[^\n]+\]\s*)*fn\s+(\w+)\s*\(', source)
    if sorted(methods) != sorted(WIRE_METHODS | {TAILNET_METHOD}):
        raise ValueError('wire源码必须保留原3方法和独立双tsnet方法')
    body = source.split(f'fn {TAILNET_METHOD}()', 1)[1]
    stages = re.search(r'for stage in \[([\d, ]+)\]', body)
    if stages is None or [int(n.strip()) for n in stages[1].split(',')] != STAGES:
        raise ValueError('双tsnet方法必须保留完整九阶段及顺序')


def source_manifest(source: Path, index_listing: str) -> tuple[dict, dict]:
    sha256, blobs = {}, {}
    for line in index_listing.splitlines():
        metadata, name = line.split('\t', 1)
        mode, blob, stage = metadata.split()
        if mode not in {'100644', '100755'} or stage != '0':
            raise ValueError(f'源码条目不是已提交普通文件: {name}')
        data = (source / name).read_bytes()
        actual_blob = hashlib.sha1(b'blob ' + str(len(data)).encode() + b'\0' + data).hexdigest()
        if actual_blob != blob:
            raise ValueError(f'源码与Git blob不一致: {name}')
        sha256[name] = hashlib.sha256(data).hexdigest()
        blobs[name] = blob
    for prefix in SOURCE_PATHS:
        if not any(name == prefix or name.startswith(prefix + '/') for name in blobs):
            raise ValueError(f'源码清单缺少: {prefix}')
    return sha256, blobs
