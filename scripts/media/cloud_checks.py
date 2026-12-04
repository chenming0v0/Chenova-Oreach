# SPDX-License-Identifier: AGPL-3.0-only
"""GitHub运行交付包中的真实ABI/renderer，记录阶段，不把静音计作音频通过。"""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys
from provenance import build_info, checksum_directory
from source_lock import REPO, dump, load_lock
from windows_sunshine import execute

sys.path.insert(0, str(REPO / 'tests/media/windows-client'))
from mode_probe.evidence import verify_bundle, verify_runtime, verify_summary


def run_checks(bundle, output, audio=False):
    output.mkdir(parents=True, exist_ok=False)
    info = build_info(load_lock(), 'windows-hosted-checks')
    info.update(status='running', checks={}, audio='pending' if audio else 'not-tested-muted',
                sunshine_pairing='pending-interactive', capture='pending-interactive', os_input='pending-interactive')
    runtime = output / '中文 空格运行目录'
    env = dict(os.environ)
    system_root = env.get('SystemRoot') or env.get('SYSTEMROOT') or r'C:\Windows'
    env['PATH'] = os.pathsep.join([
        str(runtime), str(Path(system_root) / 'System32'), system_root,
        str(Path(sys.executable).resolve().parent),
    ])

    def check(name, args, timeout=None):
        try:
            if timeout is None:
                execute(args, output / (name + '.log'), cwd=runtime, env=env)
            else:
                # DLL能力探测也可能阻塞；与独立验证器使用相同的有界失败合同。
                with (output / (name + '.log')).open('w', encoding='utf-8') as log:
                    subprocess.run([str(arg) for arg in args], cwd=runtime, env=env, stdout=log,
                                   stderr=subprocess.STDOUT, check=True, timeout=timeout)
            info['checks'][name] = 'passed'
        except Exception:
            info['checks'][name] = 'failed'
            raise
        finally:
            dump(output / 'BUILD-INFO.json', info)

    try:
        checked_out = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=REPO, text=True).strip()
        if checked_out != info['source_sha']:
            raise ValueError('hosted 检查 checkout 与 source SHA 不一致')
        provenance = verify_bundle(bundle, info, REPO)
        info['native_producer'] = provenance
        shutil.copytree(bundle / 'native', runtime)
        verify_runtime(runtime, provenance)
        check('protocol-c-abi', [runtime / 'oreach_protocol_client.exe', '--abi'])
        check('protocol-python-abi', [sys.executable, '-B', REPO / 'tests/media/protocol/abi_harness.py',
              '--library', runtime / 'oreach_media_client.dll', '--output', output / 'protocol-abi.json'])
        configuration_errors = []
        try:
            check('windows-c-abi', [runtime / 'abi_loader.exe', runtime / 'oreach_windows_media.dll'], timeout=180)
            # hosted必须证明同源生产DLL的正式配置和实际SDL软件回退。
            check('decoder-auto-probe', [sys.executable, '-B', REPO / 'tests/media/windows-client/check_mode_probe.py',
                  '--log', output / 'windows-c-abi.log', '--require-config', '--require-software'])
        except Exception as error:
            configuration_errors.append(str(error))
        try:
            check('decoder-mode-probe', [sys.executable, '-B', REPO / 'tests/media/windows-client/mode_probe/run_cloud.py',
                  '--binary', runtime / 'mode_probe_validation.exe', '--bundle', bundle,
                  '--output', output / 'mode-probe', '--require-software'])
            verify_summary(output / 'mode-probe', provenance, require_software=True)
            info['checks']['decoder-mode-probe-evidence'] = 'passed'
        except Exception as error:
            info['checks']['decoder-mode-probe-evidence'] = 'failed'
            configuration_errors.append(str(error))
        if configuration_errors:
            raise RuntimeError('配置验证失败：' + '; '.join(configuration_errors))
        # ffmpeg 仅用于生成夹具，其 Windows 构建按 ANSI 解析 argv，非 ASCII 路径会被当成非法文件名。
        fixture = Path('fixture.h264')
        check('fixture', [runtime / 'ffmpeg.exe', '-hide_banner', '-y', '-f', 'lavfi', '-i', 'testsrc2=size=1280x720:rate=30',
              '-t', '30', '-c:v', 'libx264', '-preset', 'ultrafast', '-tune', 'zerolatency', '-g', '60', '-bf', '0',
              '-pix_fmt', 'yuv420p', '-colorspace', 'bt709', '-f', 'h264', fixture])
        check('renderer', [runtime / 'renderer_smoke.exe', fixture, output / 'renderer', 'software', 'audio' if audio else 'muted'])
        check('renderer-evidence', [sys.executable, '-B', REPO / 'tests/media/windows-client/verify_evidence.py', '--smoke', output / 'renderer'])
        info.update(status='passed', audio='device-playback-passed' if audio else 'not-tested-muted')
    except Exception as error:
        info.update(status='failed', error=str(error))
        raise
    finally:
        dump(output / 'BUILD-INFO.json', info)
        checksum_directory(output)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--bundle', type=Path, required=True)
    p.add_argument('--output', type=Path, required=True)
    p.add_argument('--audio', action='store_true')
    a = p.parse_args()
    if os.environ.get('GITHUB_ACTIONS') != 'true' or os.name != 'nt' or os.environ.get('COMPUTERNAME', '').lower() == 'hei1491':
        p.error('只允许真实GitHub Windows运行')
    run_checks(a.bundle.resolve(), a.output.resolve(), a.audio)


if __name__ == '__main__':
    main()
