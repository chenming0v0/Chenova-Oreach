# SPDX-License-Identifier: AGPL-3.0-only
"""对构建 owner 已校验固定版本的 Sunshine 应用受控 host 接缝；--check 不写源码。"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--source', required=True, type=Path)
    parser.add_argument('--check', action='store_true')
    args = parser.parse_args()
    here = Path(__file__).resolve().parent
    hashes = json.loads((here / 'patch-hashes.json').read_text())
    states = []
    for name, expected in hashes.items():
        file = args.source / name
        raw = file.read_bytes() if file.exists() else b''
        actual = hashlib.sha256(raw).hexdigest()
        states.append('before' if actual == expected['before'] else 'after' if actual == expected['after'] else 'mismatch')
    if 'mismatch' in states or len(set(states)) != 1:
        raise SystemExit('固定上游文件不匹配或仅部分打过补丁；拒绝模糊应用')
    if states[0] == 'after':
        print('Controlled-host patch already verified')
        return
    command = ['patch', '--batch', '--fuzz=0', '-p1', '-i', str(here / '0001-oreach-controlled-host.patch')]
    subprocess.run(command + ['--dry-run'], cwd=args.source, check=True)
    if not args.check:
        subprocess.run(command, cwd=args.source, check=True)
        for name, expected in hashes.items():
            if hashlib.sha256((args.source / name).read_bytes()).hexdigest() != expected['after']:
                raise SystemExit('补丁应用后的精确文件 hash 不匹配：' + name)
    print('Controlled-host patch checked' if args.check else 'Controlled-host patch applied')


if __name__ == '__main__':
    main()
