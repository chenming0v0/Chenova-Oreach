# SPDX-License-Identifier: AGPL-3.0-only
"""为固定版本的 Sunshine 准备受控主机源码。"""
import argparse
from pathlib import Path
import shutil
import subprocess


def apply(source, patch, check):
    command = ['patch', '--batch', '--fuzz=0', '-p1', '-i', str(patch)]
    forward = subprocess.run(command + ['--forward', '--dry-run'], cwd=source, capture_output=True)
    if forward.returncode == 0:
        if not check:
            subprocess.run(command + ['--forward'], cwd=source, check=True)
        return
    subprocess.run(command + ['--reverse', '--dry-run'], cwd=source, check=True, stdout=subprocess.DEVNULL)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source', required=True, type=Path)
    parser.add_argument('--check', action='store_true')
    args = parser.parse_args()
    here = Path(__file__).resolve().parent
    apply(args.source, here / '0001-oreach-controlled-host.patch', args.check)
    apply(args.source, here.parents[1] / 'session-certificate.patch', args.check)
    apply(args.source, here / '0003-local-cursor.patch', args.check)
    host = here.parents[1]
    apply(args.source, host / 'video-protection.patch', args.check)
    if not args.check:
        shutil.copy2(host / 'video_protection.h', args.source / 'src/video_protection.h')


if __name__ == '__main__':
    main()
