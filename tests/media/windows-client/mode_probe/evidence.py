# SPDX-License-Identifier: AGPL-3.0-only
"""配置验证的纯文件来源与日志检查；不启动原生程序。"""
import hashlib
import json
import os
from pathlib import Path
import re
from check_mode_probe import IMPLEMENTATION, MARKER, verify_diagnostic

IDENTITY_FIELDS = ('source_sha', 'run_id', 'run_attempt', 'repository', 'lock_sha256')
REQUIRED_BINARIES = ('mode_probe_validation.exe', 'oreach_windows_media.dll', 'abi_loader.exe')
LIFECYCLE = {'version': 1, 'bridge_wait_wake_stop': True, 'projection_cases': 32,
             'active_isolation': True, 'initialization_failure_recovered': True,
             'decoder_failure_released': True, 'resources_released': True, 'throughput_measured': False}


def sha256(path):
    with Path(path).open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def read(path):
    return json.loads(Path(path).read_text(encoding='utf-8'))


def current_identity(root):
    return dict(source_sha=os.environ.get('GITHUB_SHA'), run_id=os.environ.get('GITHUB_RUN_ID'),
                run_attempt=os.environ.get('GITHUB_RUN_ATTEMPT'), repository=os.environ.get('GITHUB_REPOSITORY'),
                lock_sha256=sha256(root / 'third_party/media/upstreams.lock.json'))


def verify_bundle(bundle, expected, root):
    """同一 producer 的构建身份、固定来源和 native 文件必须一起匹配。"""
    if not re.fullmatch(r'[a-f0-9]{40}', expected.get('source_sha') or ''):
        raise ValueError('需要完整云端 source SHA')
    for field in ('run_id', 'run_attempt'):
        if not re.fullmatch(r'[1-9][0-9]*', str(expected.get(field, ''))):
            raise ValueError('需要真实云端 run/attempt：' + field)
    producer = read(bundle / 'BUILD-INFO.json')
    for field in IDENTITY_FIELDS:
        if not expected.get(field) or producer.get(field) != expected[field]:
            raise ValueError('Windows native producer 来源不符：' + field)
    if producer.get('stage') != 'windows-native-clients' or producer.get('status') != 'built':
        raise ValueError('Windows native producer 未成功构建')
    if producer.get('checked_out_sha') != expected['source_sha']:
        raise ValueError('producer 实际 checkout 不符')
    source_hash = sha256(root / 'engine/client/windows/sources.json')
    if producer.get('windows_media_sources_sha256') != source_hash:
        raise ValueError('Moonlight 固定来源 manifest 不符')
    ledger = read(bundle / 'file-manifest.json')
    names = [row['path'] for row in ledger]
    if len(names) != len(set(names)):
        raise ValueError('producer 文件清单重复')
    declared = {row['path']: row for row in ledger if row['path'].startswith('native/')}
    actual = {'native/' + path.name: path for path in (bundle / 'native').iterdir() if path.is_file()}
    if declared.keys() != actual.keys() or any('native/' + name not in actual for name in REQUIRED_BINARIES):
        raise ValueError('producer 缺少必需验证器/DLL 或 native 清单不完整')
    runtime_hashes = {}
    for name, path in actual.items():
        digest = sha256(path)
        if digest != declared[name]['sha256'] or path.stat().st_size != declared[name]['size']:
            raise ValueError('producer native 文件 hash/size 不符：' + name)
        runtime_hashes[path.name] = digest
    return {**{field: expected[field] for field in IDENTITY_FIELDS},
            'producer_build_info_sha256': sha256(bundle / 'BUILD-INFO.json'),
            'producer_file_manifest_sha256': sha256(bundle / 'file-manifest.json'),
            'source_manifest_sha256': source_hash, 'runtime_sha256': runtime_hashes,
            'binary_sha256': runtime_hashes['mode_probe_validation.exe'],
            'library_sha256': runtime_hashes['oreach_windows_media.dll']}


def verify_runtime(runtime, provenance):
    for name, digest in provenance['runtime_sha256'].items():
        if sha256(runtime / name) != digest:
            raise ValueError('暂存运行文件与 producer 不符：' + name)


def verify_log(log, require_software=False):
    text = log.read_text(encoding='utf-8')
    records = [json.loads(line.split(MARKER, 1)[1]) for line in text.splitlines() if MARKER in line]
    assert len(records) == 3 and all(row['implementation'] == IMPLEMENTATION for row in records), '缺少本轮三代配置诊断'
    assert len({row['process_id'] for row in records}) == 1, '配置诊断跨进程'
    assert [row['probe_id'] for row in records] == [1, 2, 3], '配置诊断代次不连续'
    assert all(records[i]['observed_monotonic_us'] < records[i + 1]['observed_monotonic_us'] for i in range(2))
    results = [verify_diagnostic(row, require_software and index != 1) for index, row in enumerate(records)]
    assert results[0]['available'] and results[2]['available'], '正常配置或恢复配置不可用'
    assert records[1]['reason'] == 'sdl_video_initialization_failed' and not results[1]['available']
    marker = 'OREACH_MODE_PROBE_LIFECYCLE '
    lifecycle = [json.loads(line.split(marker, 1)[1]) for line in text.splitlines() if marker in line]
    assert lifecycle == [LIFECYCLE], '缺少完整生命周期验收'
    return {'probes': results, 'lifecycle': lifecycle[0]}


def verify_summary(output, provenance, require_software=False):
    summary = read(output / 'mode-probe.json')
    if summary.get('kind') != 'moonlight_real_configuration' or summary.get('status') != 'passed':
        raise ValueError('独立配置验证未通过：' + str(summary.get('error', summary.get('status'))))
    for field, value in provenance.items():
        if summary.get(field) != value:
            raise ValueError('配置证据来源不符：' + field)
    if summary.get('throughput_measured') is not False:
        raise ValueError('配置验证不能声明实测吞吐')
    if summary.get('log_sha256') != sha256(output / 'mode-probe.log'):
        raise ValueError('配置日志 hash 不符')
    verified = verify_log(output / 'mode-probe.log', require_software)
    if any(summary.get(field) != value for field, value in verified.items()):
        raise ValueError('配置摘要与原始日志不符')
    return summary
