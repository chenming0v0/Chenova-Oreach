# SPDX-License-Identifier: AGPL-3.0-only
"""仅供纯Python测试：文件内容不可执行，所有摘要均为mock。"""
import json
from check_mode_probe import MARKER
from test_mode_probe import config_result
from mode_probe.evidence import LIFECYCLE, sha256

BINARIES = ('oreach_media_client.dll', 'oreach_windows_media.dll', 'oreach_protocol_client.exe',
            'abi_loader.exe', 'renderer_smoke.exe', 'input_roundtrip.exe', 'mode_probe_validation.exe')


def dump(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')


def identity(root):
    return dict(source_sha='a' * 40, run_id='387', run_attempt='1', repository='mock/fixture',
                lock_sha256=sha256(root / 'third_party/media/upstreams.lock.json'))


def bundle(path, root):
    native = path / 'native'; native.mkdir(parents=True)
    for name in (*BINARIES, 'ffmpeg.exe', 'ffprobe.exe', 'mock-dependency.dll'):
        (native / name).write_bytes(('mock-not-executable:' + name).encode())
    expected = identity(root)
    producer = dict(expected, stage='windows-native-clients', status='built', checked_out_sha=expected['source_sha'],
                    windows_media_sources_sha256=sha256(root / 'engine/client/windows/sources.json'))
    dump(path / 'BUILD-INFO.json', producer)
    dump(path / 'file-manifest.json', [{'path': 'native/' + p.name, 'sha256': sha256(p), 'size': p.stat().st_size}
                                     for p in native.iterdir()])
    return expected


def log_text():
    records = [config_result() for _ in range(3)]
    for index, record in enumerate(records, 1):
        record.update(probe_id=index, observed_monotonic_us=index * 100)
    records[1].update(available=False, published_max_fps=0, reason='sdl_video_initialization_failed')
    for row in records[1]['modes']:
        row.update(initialize_accepted=False, pull_ready=False, cleanup_completed=False,
                   fps_configure_accepted=False, backend='', reason='not_probed')
    return '\n'.join([*(MARKER + json.dumps(row) for row in records),
                      'OREACH_MODE_PROBE_LIFECYCLE ' + json.dumps(LIFECYCLE)]) + '\n'
