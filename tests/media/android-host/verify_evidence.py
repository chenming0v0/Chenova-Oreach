# SPDX-License-Identifier: AGPL-3.0-only
"""核验云端采集的证据索引及文件哈希；不生成成功证据，不替代截图/录像人工复核。"""
import argparse
import hashlib
import json
from pathlib import Path


def verify(index: Path):
    data = json.loads(index.read_text(encoding='utf-8'))
    assert data['schema_version'] == 1 and data['capture_source'] == 'android_media_projection'
    assert data['client_decode_source'] == 'moonlight_common_c'
    assert data['duration_ms'] >= 30000 and len(data['nonce']) >= 16
    base = index.resolve().parent
    artifacts = {}
    for item in data['artifacts']:
        path = (base/item['path']).resolve()
        assert base in path.parents and path.is_file(), '证据文件必须位于证据目录'
        assert hashlib.sha256(path.read_bytes()).hexdigest() == item['sha256'], path
        artifacts[item['path']] = item['kind']
    for kind in ['system-consent-video','client-render-video','host-ui-events','native-log','device-metadata']:
        assert kind in artifacts.values(), f'缺少 {kind}'
    samples = data['presented_samples']
    assert len(samples) >= 3
    assert samples[-1]['monotonic_ms'] - samples[0]['monotonic_ms'] >= 30000
    previous = -1
    for sample in samples:
        assert sample['nonce'] == data['nonce'] and sample['source'] == 'client_rendered_pixels'
        assert sample['frame_index'] > previous
        assert artifacts[sample['screenshot']] == 'client-screenshot'
        previous = sample['frame_index']
    for kind in ['button','text']:
        result = next(value for value in data['input_results'] if value['kind'] == kind)
        assert result['source'] == 'host_application_observation' and result['transport'] == 'gamestream'
        assert result['nonce'] == data['nonce'] and result['observed'] == result['expected']
        assert result['observed'] != result['before'] and artifacts[result['artifact']] == 'host-ui-events'
    for case in ['deny_projection','stop_after_consent','duplicate_token_api34','rotation_reconsent',
                 'accessibility_disabled','disconnect_release','restart','protected_content']:
        result = data['cases'][case]
        assert result['status'] == 'passed' and result['artifacts']
        assert all(path in artifacts for path in result['artifacts'])
    assert data['stop']['closed'] is True and data['stop']['old_capture_id_rejected'] is True
    assert data['stop']['old_generation_input_rejected'] is True
    print('证据索引和文件完整性核验通过；仍须审阅实际授权录像、呈现画面及应用输入变化。')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('index', type=Path)
    verify(parser.parse_args().index)
