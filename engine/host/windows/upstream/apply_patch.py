# SPDX-License-Identifier: AGPL-3.0-only
"""为固定版本的 Sunshine 准备受控主机源码。"""
import argparse
from pathlib import Path
import shutil
import subprocess
import tempfile


def apply(source, patch, check):
    command = ['patch', '--batch', '--fuzz=0', '-p1', '-i', str(patch)]
    forward = subprocess.run(command + ['--forward', '--dry-run'], cwd=source, capture_output=True)
    if forward.returncode == 0:
        if not check:
            subprocess.run(command + ['--forward'], cwd=source, check=True)
        return
    subprocess.run(command + ['--reverse', '--dry-run'], cwd=source, check=True, stdout=subprocess.DEVNULL)


def unapply(source, patch):
    command = ['patch', '--batch', '--fuzz=0', '-p1', '-i', str(patch)]
    subprocess.run(command + ['--reverse', '--dry-run'], cwd=source, check=True, stdout=subprocess.DEVNULL)
    subprocess.run(command + ['--reverse'], cwd=source, check=True, stdout=subprocess.DEVNULL)


def is_fully_applied(source, patches):
    with tempfile.TemporaryDirectory(prefix='oreach-host-patch-state-') as temporary:
        staged = Path(temporary) / 'source'
        shutil.copytree(source, staged)
        try:
            for patch in reversed(patches):
                unapply(staged, patch)
            return True
        except subprocess.CalledProcessError:
            return False


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source', required=True, type=Path)
    parser.add_argument('--check', action='store_true')
    args = parser.parse_args()
    here = Path(__file__).resolve().parent
    host = here.parents[1]
    patches = (here / '0001-oreach-controlled-host.patch',
               host / 'session-certificate.patch', host / 'video-protection.patch',
               here / '0002-session-display-switch.patch', here / '0003-local-cursor.patch',
               host / 'video-feedback.patch')
    engine = host.parent
    if args.check:
        # Accept either pristine or fully patched input, validating the entire ordered chain in isolation.
        if is_fully_applied(args.source, patches):
            return
        with tempfile.TemporaryDirectory(prefix='oreach-host-patch-check-') as temporary:
            forward_tree = Path(temporary) / 'forward'
            shutil.copytree(args.source, forward_tree)
            for patch in patches:
                apply(forward_tree, patch, False)
    else:
        if not is_fully_applied(args.source, patches):
            for patch in patches:
                apply(args.source, patch, False)
        for header in ('video_protection.h', 'video_fec_blocks.h', 'video_fec_rate.h'):
            shutil.copy2(host / header, args.source / 'src' / header)
        shutil.copy2(engine / 'video_fec_feedback.h', args.source / 'src/video_fec_feedback.h')


if __name__ == '__main__':
    main()
