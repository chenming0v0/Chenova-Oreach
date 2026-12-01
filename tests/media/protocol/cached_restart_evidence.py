# SPDX-License-Identifier: AGPL-3.0-only
"""缓存重启的纯文件证据合同；不加载动态库或执行媒体。"""
import hashlib
import os
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[3]
CHECKS = {
    'one_pair_two_new_native_restarts',
    'all_five_missing_cache_entries_fail_without_writes',
    'changed_offer', 'host_revoked_cached_pair', 'changed_tls_certificate', 'cancel_in_https_serverinfo',
}
SOURCE_FILES = (
    'engine/media-client/native/client_bridge.c',
    'engine/media-client/native/client_stream_control.h',
    'engine/media-client/native/gamestream_http.c',
    'engine/media-client/native/pairing_store.c',
    'third_party/media/patches/moonlight/0001-embedded-identity-pinning.patch',
    'tests/media/protocol/cached_restart_native.py',
    'tests/media/protocol/cached_restart_cloud.py',
    'tests/media/protocol/cached_restart_evidence.py',
    'tests/media/protocol/client_stream_exports.py',
    'tests/media/protocol/native_client.py',
    'tests/media/protocol/sunshine_harness.py',
    '.github/workflows/media-control2.yml',
)


def sha(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def identity():
    result = {key: os.environ[env] for key, env in (
        ('source_sha', 'GITHUB_SHA'), ('run_id', 'GITHUB_RUN_ID'), ('run_attempt', 'GITHUB_RUN_ATTEMPT'))}
    if not re.fullmatch('[0-9a-f]{40}', result['source_sha']):
        raise ValueError('需要候选完整 SHA')
    return result


def bindings(library, sunshine):
    return {**identity(), 'runtime_sha256': {'oreach_media_client.dll': sha(library), 'sunshine.exe': sha(sunshine)},
            'source_sha256': {name: sha(ROOT / name) for name in SOURCE_FILES}}


def verify_native(record, expected):
    for key, value in expected.items():
        if record.get(key) != value:
            raise ValueError('缓存重启来源不匹配：' + key)
    if record.get('status') != 'passed' or record.get('kind') != 'real-native-cached-restart':
        raise ValueError('真实 native/HTTPS 缓存重启尚未通过')
    checks = record.get('checks', {})
    if set(checks) != CHECKS or record.get('pin_submissions') != 1:
        raise ValueError('必须执行一次 PIN、双重启和全部六项检查')
    for name in ('one_pair_two_new_native_restarts', 'all_five_missing_cache_entries_fail_without_writes'):
        if checks[name] is not True:
            raise ValueError(name + '未通过')
    for name, code in (('changed_offer', -19), ('host_revoked_cached_pair', -16),
                       ('changed_tls_certificate', -19), ('cancel_in_https_serverinfo', -22)):
        if not isinstance(checks[name], dict) or checks[name].get('code') != code:
            raise ValueError(name + '没有精确的原生拒绝码')
    streams = record.get('streams', [])
    if len(streams) != 3:
        raise ValueError('必须有三次真实 native 启动')
    handles = set()
    for revision, bitrate, stream in zip((1, 2, 3), (8000, 14000, 8000), streams):
        if (stream.get('revision') != revision or stream.get('requested_bitrate_kbps') != bitrate
                or stream.get('received_access_units', 0) <= 0 or stream.get('native_handle', 0) <= 0):
            raise ValueError('双重启缺少当前新句柄/预算/实际访问单元')
        handles.add(stream['native_handle'])
        frame = stream.get('first_access_unit', {})
        if frame.get('bytes', 0) <= 0 or not re.fullmatch('[0-9a-f]{64}', frame.get('sha256', '')):
            raise ValueError('缺少真实压缩访问单元摘要')
        if (not stream.get('context') or not stream.get('endpoint')
                or stream['context'] != streams[0]['context'] or stream['endpoint'] != streams[0]['endpoint']):
            raise ValueError('重启改变了原 native 会话/固定端点')
    if len(handles) != 3:
        raise ValueError('三次启动必须使用不同 native 句柄')
    if record.get('cleanup') != {'client_closed': True, 'host_exited': True, 'host_reader_joined': True}:
        raise ValueError('native 或 host 未完成回收')
    return {'checks': sorted(CHECKS), 'streams': 3, 'pin_submissions': 1,
            'platform_decode_present': False, 'manager_route_epoch': False}
