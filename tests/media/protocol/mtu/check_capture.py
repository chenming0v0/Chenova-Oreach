# SPDX-License-Identifier: AGPL-3.0-only
"""GitHub云端从真实pcap提取UDP长度证据；原始载荷不写入公开报告。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--pcap', type=Path, required=True)
    parser.add_argument('--base', type=int, default=47989)
    parser.add_argument('--control-mtu', type=int, choices=[576, 900, 1400], default=900)
    parser.add_argument('--require-audio-peak', type=int, choices=[1320])
    parser.add_argument('--quic-port', type=int, action='append', default=[])
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted':
        parser.error('仅GitHub托管云端执行抓包解析')
    fields = ['frame.cap_len', 'frame.len', 'udp.srcport', 'udp.dstport', 'udp.length', 'udp.payload']
    command = ['tshark', '-n', '-r', str(args.pcap), '-Y', 'udp', '-T', 'fields', '-E', 'occurrence=f']
    for field in fields:
        command += ['-e', field]
    result = subprocess.run(command, check=True, capture_output=True, text=True)
    evidence = {'schema': 1, 'kind': 'real-media-udp-capture', 'passed': False, 'media_presented': False,
                'pcap_sha256': hashlib.sha256(args.pcap.read_bytes()).hexdigest(),
                'run_id': os.environ.get('GITHUB_RUN_ID'), 'channels': {}}
    channels = evidence['channels']
    def record(name, length, maximum):
        item = channels.setdefault(name, {'packets': 0, 'max_udp_payload': 0, 'bound': maximum})
        item['packets'] += 1
        item['max_udp_payload'] = max(item['max_udp_payload'], length)
        if length > maximum:
            raise ValueError(f'{name}: captured_udp={length} > bound={maximum}')
    try:
        for line in result.stdout.splitlines():
            parts = line.split('\t')
            if len(parts) != len(fields):
                raise ValueError('缺失UDP字段或抓包格式不支持')
            cap, wire, src, dst, udp, payload = parts
            if not udp:
                continue
            src, dst, length = int(src), int(dst), int(udp)-8
            ports = {src, dst}
            if not ports.intersection({args.base+9, args.base+10, args.base+11, *args.quic_port}):
                continue
            body = bytes.fromhex(payload.replace(':', ''))
            if int(cap) != int(wire) or len(body) != length:
                raise ValueError('抓包截断或不是完整UDP包，拒绝作为长度证据')
            if ports.intersection(args.quic_port):
                record('outer_quic', length, 1452)
            elif args.base+10 in ports:
                record('control', length, args.control_mtu)
            elif args.base+9 in ports:
                record('video', length, 1088)
            elif src == args.base+11:
                if len(body) < 12 or body[0] >> 6 != 2:
                    raise ValueError('host音频端口未产生预期RTP包')
                kind = body[1] & 127
                if kind not in (97, 127):
                    raise ValueError(f'未知音频RTP类型: {kind}')
                record('audio_data' if kind == 97 else 'audio_fec', length, 1308 if kind == 97 else 1320)
        for name in ['video', 'control', 'audio_data', 'audio_fec']:
            if not channels.get(name, {}).get('packets'):
                raise ValueError(f'缺少实际{name}包')
        if args.require_audio_peak and channels['audio_fec']['max_udp_payload'] != args.require_audio_peak:
            raise ValueError('没有观察到要求的7.1高质量实际音频极值')
        if args.quic_port and not channels.get('outer_quic', {}).get('packets'):
            raise ValueError('没有观察到指定正式QUIC端口')
        evidence['passed'] = True
    finally:
        args.output.write_text(json.dumps(evidence, indent=2)+'\n', encoding='utf-8')


if __name__ == '__main__':
    main()
