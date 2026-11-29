# SPDX-License-Identifier: AGPL-3.0-only
"""读取云端 llvm-nm/readelf 文本，拒绝意外公共符号和共享第三方库。"""
import argparse
from pathlib import Path
import re


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('symbols', type=Path)
    parser.add_argument('elf', type=Path)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[3]
    expected = set(re.findall(r'oreach_media_android_host_\w+_v1', (root/'engine/host/android/native/export.map').read_text()))
    actual = set()
    for line in args.symbols.read_text().splitlines():
        fields = line.split()
        if not fields: continue
        name = fields[-1].split('@')[0]
        if name == 'OREACH_ANDROID_HOST_1': continue
        actual.add(name)
    assert actual == expected, f'动态导出不符: extra={actual-expected}, missing={expected-actual}'
    text = args.elf.read_text()
    needed = re.findall(r'\(NEEDED\).*?\[(.*?)\]', text)
    allowed = {'libc.so','libm.so','libdl.so','liblog.so','libandroid.so','libc++_shared.so'}
    assert needed and set(needed) <= allowed, f'共享依赖未隔离: {set(needed)-allowed}'
    loads = [line.split()[-1] for line in text.splitlines() if line.strip().startswith('LOAD ')]
    assert loads and all(int(value, 0) >= 16384 for value in loads), 'ELF LOAD必须至少16KB对齐'
    print('ELF导出、共享依赖与LOAD对齐检查通过')


if __name__ == '__main__': main()
