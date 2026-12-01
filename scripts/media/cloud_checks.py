# SPDX-License-Identifier: AGPL-3.0-only
"""GitHub运行交付包中的真实ABI/renderer，记录阶段，不把静音计作音频通过。"""
import argparse
import json
import os
from pathlib import Path
import shutil
import sys
from provenance import build_info, checksum_directory
from source_lock import REPO, dump, load_lock
from windows_sunshine import execute


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--bundle', type=Path, required=True)
    p.add_argument('--output', type=Path, required=True)
    p.add_argument('--audio', action='store_true')
    a = p.parse_args()
    if os.environ.get('GITHUB_ACTIONS') != 'true' or os.name != 'nt' or os.environ.get('COMPUTERNAME', '').lower() == 'hei1491':
        p.error('只允许真实GitHub Windows运行')
    output = a.output.resolve(); output.mkdir(parents=True, exist_ok=False)
    info = build_info(load_lock(), 'windows-hosted-checks')
    info.update(status='running', checks={}, audio='pending' if a.audio else 'not-tested-muted',
                sunshine_pairing='pending-interactive', capture='pending-interactive', os_input='pending-interactive')
    runtime = output / '中文 空格运行目录'
    shutil.copytree(a.bundle.resolve() / 'native', runtime)
    env = dict(os.environ)
    system_root = env.get('SystemRoot') or env.get('SYSTEMROOT') or r'C:\Windows'
    env['PATH'] = os.pathsep.join([
        str(runtime), str(Path(system_root) / 'System32'), system_root,
        str(Path(sys.executable).resolve().parent),
    ])
    def check(name, args):
        execute(args, output / (name + '.log'), cwd=runtime, env=env)
        info['checks'][name] = 'passed'
        dump(output / 'BUILD-INFO.json', info)
    try:
        check('protocol-c-abi', [runtime / 'oreach_protocol_client.exe', '--abi'])
        check('protocol-python-abi', [sys.executable, '-B', REPO / 'tests/media/protocol/abi_harness.py',
              '--library', runtime / 'oreach_media_client.dll', '--output', output / 'protocol-abi.json'])
        check('windows-c-abi', [runtime / 'abi_loader.exe', runtime / 'oreach_windows_media.dll'])
        # 固定 hosted 场景验证 AUTO 的实际软件回退；样本成功不提升目标 FPS 证据等级。
        check('decoder-auto-probe', [sys.executable, '-B', REPO / 'tests/media/windows-client/check_mode_probe.py',
              '--log', output / 'windows-c-abi.log', '--require-software'])
        # ffmpeg 仅用于生成夹具，其 Windows 构建按 ANSI 解析 argv，非 ASCII 路径会被当成非法文件名。
        fixture = Path('fixture.h264')
        check('fixture', [runtime / 'ffmpeg.exe', '-hide_banner', '-y', '-f', 'lavfi', '-i', 'testsrc2=size=1280x720:rate=30',
              '-t', '30', '-c:v', 'libx264', '-preset', 'ultrafast', '-tune', 'zerolatency', '-g', '60', '-bf', '0',
              '-pix_fmt', 'yuv420p', '-colorspace', 'bt709', '-f', 'h264', fixture])
        check('renderer', [runtime / 'renderer_smoke.exe', fixture, output / 'renderer', 'software', 'audio' if a.audio else 'muted'])
        check('renderer-evidence', [sys.executable, '-B', REPO / 'tests/media/windows-client/verify_evidence.py', '--smoke', output / 'renderer'])
        info.update(status='passed', audio='device-playback-passed' if a.audio else 'not-tested-muted')
    except Exception as error:
        info.update(status='failed', error=str(error))
        raise
    finally:
        dump(output / 'BUILD-INFO.json', info)
        checksum_directory(output)


if __name__ == '__main__':
    main()
