#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""仅在真正云端执行：使用 FFmpeg 生成真实 H.264/Opus 解码样本。"""
import argparse
import json
import os
import re
import struct
import subprocess
from pathlib import Path


def pack(path, packets):
    with path.open('wb') as output:
        for packet in packets:
            output.write(struct.pack('>I', len(packet)))
            output.write(packet)


def ogg_packets(data):
    offset, partial = 0, bytearray()
    while offset < len(data):
        if data[offset:offset + 4] != b'OggS':
            raise ValueError('invalid Ogg page')
        segments = data[offset + 26]
        lengths = data[offset + 27:offset + 27 + segments]
        start = offset + 27 + segments
        for length in lengths:
            partial.extend(data[start:start + length])
            start += length
            if length < 255:
                yield bytes(partial)
                partial.clear()
        offset = start
    if partial:
        raise ValueError('incomplete Ogg packet')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('RUNNER_NAME', '').lower() == 'hei1491':
        raise SystemExit('必须在真正云端 GitHub Actions 生成样本')
    args.output.mkdir(parents=True, exist_ok=True)
    video = args.output / 'source.h264'
    audio = args.output / 'source.ogg'
    subprocess.run(['ffmpeg', '-y', '-f', 'lavfi', '-i', 'testsrc2=size=1280x720:rate=30', '-t', '4',
                    '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-profile:v', 'high', '-tune', 'zerolatency',
                    '-x264-params', 'aud=1:repeat-headers=1:keyint=30:min-keyint=30:scenecut=0:bframes=0',
                    '-f', 'h264', str(video)], check=True)
    subprocess.run(['ffmpeg', '-y', '-f', 'lavfi', '-i', 'sine=frequency=440:sample_rate=48000', '-t', '4',
                    '-ac', '2', '-c:a', 'libopus', '-frame_duration', '20', str(audio)], check=True)
    data = video.read_bytes()
    nals = list(re.finditer(b'\x00\x00(?:\x00)?\x01', data))
    aud = [m.start() for m in nals if (data[m.end()] & 31) == 9]
    if not aud or aud[0] != 0:
        raise ValueError('H.264 sample lacks initial AUD')
    units = [data[a:b] for a, b in zip(aud, aud[1:] + [len(data)])]
    opus = [p for p in ogg_packets(audio.read_bytes()) if not p.startswith((b'OpusHead', b'OpusTags'))]
    if len(units) != 120 or len(opus) < 150:
        raise ValueError('incomplete encoded fixtures')
    pack(args.output / 'video.au', units)
    pack(args.output / 'audio.opus', opus)
    (args.output / 'fixture.json').write_text(json.dumps({'width': 1280, 'height': 720, 'fps': 30,
        'access_units': len(units), 'opus_packets': len(opus), 'sample_rate': 48000, 'channels': 2}, indent=2) + '\n')


if __name__ == '__main__':
    main()
