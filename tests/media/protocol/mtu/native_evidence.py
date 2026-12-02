# SPDX-License-Identifier: AGPL-3.0-only
"""原生CTest结果须保留全部九档Opus/CBC与三种双向ENet协商。"""
import json
import re

MODES = {(2, 96000, 5), (2, 96000, 10), (2, 512000, 5),
         (6, 256000, 5), (6, 256000, 10), (6, 1536000, 5),
         (8, 450000, 5), (8, 450000, 10), (8, 2048000, 5)}


def verify_native(text):
    rows = [json.loads(m[1]) for m in re.finditer(r'^\d+: (\{"kind":"real-(?:opus-cbc-length|enet-udp)"[^\n]+\})$', text, re.M)]
    audio = [v for v in rows if v['kind'] == 'real-opus-cbc-length']
    enet = [v for v in rows if v['kind'] == 'real-enet-udp']
    if len(audio) != 9 or {(v['channels'], v['bitrate'], v['duration_ms']) for v in audio} != MODES:
        raise ValueError('缺少或重复实际Opus九档结果')
    for v in audio:
        bound = (v['bitrate'] * v['duration_ms'] + 4000) // 8000
        if v['opus_bound'] != bound or not 24 < v['fec_udp_max'] <= (bound // 16 + 1) * 16 + 24:
            raise ValueError('实际Opus/CBC长度超限或界限错误')
    if max(v['fec_udp_max'] for v in audio) != 1320:
        raise ValueError('缺少实际1320音频FEC长度')
    if len(enet) != 3 or {v['negotiated_mtu'] for v in enet} != {576, 900, 1400}:
        raise ValueError('缺少或重复ENet576/900/1400结果')
    if any(v['client_received_max'] != v['negotiated_mtu'] or v['server_received_max'] != v['negotiated_mtu'] for v in enet):
        raise ValueError('ENet双方实际UDP边界不一致')
    passed = re.findall(r'Test\s+#\d+: (upstream_\w+_mtu)\s+\.+\s+Passed', text)
    if sorted(passed) != ['upstream_audio_mtu', 'upstream_enet_mtu'] or '100% tests passed, 0 tests failed out of 2' not in text:
        raise ValueError('原生CTest方法/数量/成功汇总不完整')
    return {'audio_modes': audio, 'enet_modes': enet, 'ctest_passed': 2}
