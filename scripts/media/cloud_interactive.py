# SPDX-License-Identifier: AGPL-3.0-only
"""仅在明确登记的云端交互桌面运行真实host/配对/呈现/OS输入/非静音音频。"""
import argparse
import ctypes as C
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
from cloud_audio import install_probe, tone
from archive_io import sha256
from provenance import build_info, checksum_directory
from source_lock import REPO, dump, load_lock
from windows_sunshine import execute


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for name in ['clients', 'sunshine', 'harness', 'os-window', 'tesseract', 'output']:
        p.add_argument('--' + name, type=Path, required=True)
    a = p.parse_args()
    if os.name != 'nt' or os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('COMPUTERNAME', '').lower() == 'hei1491':
        p.error('只允许真正云端GitHub Windows交互runner，禁止当前电脑')
    if os.environ.get('OREACH_CLOUD_INTERACTIVE') != 'true':
        p.error('需要明确登记OREACH_CLOUD_INTERACTIVE=true的云端交互资源')
    output = a.output.resolve(); output.mkdir(parents=True, exist_ok=False)
    info = build_info(load_lock(), 'windows-interactive-media')
    info.update(status='running', route='loopback', full_application='pending-cross-platform-routes')
    runtime = a.clients.resolve() / 'native'
    os.environ['PATH'] = str(runtime) + os.pathsep + os.environ['PATH']
    os.environ['CI'] = 'true'
    private = output.parent / (output.name + '-private')
    private.mkdir(exist_ok=False)
    import winsound
    try:
        from cloud_tools import prepare
        prepare(output / 'tooling')
        user = C.WinDLL('user32', use_last_error=True)
        user.OpenInputDesktop.argtypes = [C.c_uint32, C.c_bool, C.c_uint32]
        user.OpenInputDesktop.restype = C.c_void_p
        user.CloseDesktop.argtypes = [C.c_void_p]
        desk = user.OpenInputDesktop(0, False, 1)
        if not desk:
            raise RuntimeError('缺少可用交互桌面；服务Session0不能运行采集验收')
        user.CloseDesktop(desk)
        user.SetProcessDPIAware()
        if user.GetSystemMetrics(0) < 2560 or user.GetSystemMetrics(1) < 1440:
            raise RuntimeError('云端桌面需至少2560x1440，允许实际测试窗口与renderer同时可见')
        if C.WinDLL('winmm').waveOutGetNumDevs() < 1:
            raise RuntimeError('云端缺少真实默认音频输出设备')
        for path in [a.harness, a.os_window, a.tesseract, a.sunshine / 'resources/media/sunshine/sunshine.exe']:
            if not path.resolve().is_file():
                raise ValueError('缺少真实云端测试输入：' + str(path))
        info['tesseract'] = {'sha256': sha256(a.tesseract.resolve()), 'version': subprocess.check_output([str(a.tesseract.resolve()), '--version'], text=True, encoding='utf-8', errors='replace').strip()}
        info['host_tools'] = {path.name: sha256(path.resolve()) for path in [a.harness, a.os_window]}
        for script, extra, result in [
            ('run_lifecycle.py', [], 'host-lifecycle'),
            ('run_protocol_os.py', ['--library', runtime / 'oreach_media_client.dll', '--window', a.os_window.resolve()], 'host-protocol-os')]:
            try:
                execute([sys.executable, '-B', REPO / 'tests/media/windows-host' / script,
                         '--harness', a.harness.resolve(), '--install', a.sunshine.resolve(),
                         '--output', private / result, *extra], output / (result + '.log'))
            finally:
                # 失败也保留白名单证据；身份与私有配置留在隔离目录。
                dest = output / result; dest.mkdir()
                for name in ['lifecycle.json', 'protocol-os.json', 'os-events.json', 'received.h264', 'host-observation.json', 'window-current.json']:
                    src = private / result / name
                    if src.is_file():
                        shutil.copy2(src, dest / name)
        frequency = tone(output / 'source-tone.wav')
        winsound.PlaySound(str(output / 'source-tone.wav'), winsound.SND_FILENAME | winsound.SND_ASYNC | winsound.SND_LOOP)
        sys.path[:0] = [str(REPO / 'tests/media/protocol'), str(REPO / 'tests/media/windows-client')]
        import sunshine_harness
        original_host = sunshine_harness.Sunshine
        class PrivateHost(original_host):
            def start(self):
                previous = os.environ.get('OREACH_PRIVATE_STATE_DIR')
                os.environ['OREACH_PRIVATE_STATE_DIR'] = str(self.directory.resolve())
                try:
                    super().start()
                finally:
                    if previous is None:
                        os.environ.pop('OREACH_PRIVATE_STATE_DIR', None)
                    else:
                        os.environ['OREACH_PRIVATE_STATE_DIR'] = previous
        sunshine_harness.Sunshine = PrivateHost
        opus = list(runtime.glob('*opus*.dll'))
        if len(opus) != 1:
            raise ValueError('固定Opus运行库必须唯一')
        records = install_probe(opus[0], output, frequency)
        import run_live_cloud
        live = private / 'live'
        sys.argv = ['run_live_cloud.py', '--protocol', str(runtime / 'oreach_media_client.dll'),
                    '--sinks', str(runtime / 'oreach_windows_media.dll'),
                    '--sunshine', str((a.sunshine / 'resources/media/sunshine/sunshine.exe').resolve()),
                    '--input-window', str(runtime / 'input_roundtrip.exe'), '--tesseract', str(a.tesseract.resolve()),
                    '--output', str(live)]
        try:
            run_live_cloud.main()
        finally:
            for pattern in ['*.bmp', 'live-evidence.json', 'host-observation.json', 'window-current.json']:
                for path in live.glob(pattern):
                    shutil.copy2(path, output / path.name)
        if len(records) != 2:
            raise ValueError('两次连接均需真实音频证据')
        info.update(status='passed', media_e2e='windows-native-loopback-passed', audio='verified-system-tone-and-device-consumption')
    except Exception as error:
        info.update(status='failed', error=str(error))
        raise
    finally:
        winsound.PlaySound(None, 0)
        dump(output / 'BUILD-INFO.json', info)
        checksum_directory(output)


if __name__ == '__main__':
    main()
