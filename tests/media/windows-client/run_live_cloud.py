# SPDX-License-Identifier: AGPL-3.0-only
"""真实 Sunshine 原生闭环；loopback 只验本机平台链路，正式路由仍由主代理验收。"""
import argparse
import ctypes as C
from ctypes import wintypes as W
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import time
import uuid


def wait_until(test, timeout=10):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        value = test()
        if value:
            return value
        time.sleep(.05)
    raise TimeoutError('真实媒体或 OS 输入证据超时')


def main():
    p = argparse.ArgumentParser()
    for name in ('protocol', 'sinks', 'sunshine', 'input-window', 'tesseract', 'output'):
        p.add_argument('--' + name, type=Path, required=True)
    p.add_argument('--base', type=int, default=47989)
    a = p.parse_args()
    if os.name != 'nt' or os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('COMPUTERNAME', '').lower() == 'hei1491':
        p.error('只允许真正云端 GitHub Windows 交互 runner')
    user = C.WinDLL('user32', use_last_error=True)
    user.SetProcessDPIAware()
    width, height = user.GetSystemMetrics(0), user.GetSystemMetrics(1)
    if width < 2560 or height < 1440:
        p.error('真实单机闭环要求至少 2560x1440 桌面，确保 host 测试窗口与客户端窗口均可见')
    root = Path(__file__).resolve().parents[3]
    sys.path.insert(0, str(root / 'tests/media/protocol'))
    from native_client import Client, configuration
    from sunshine_harness import Sunshine, pair
    from live_sinks import LiveSinks
    output = a.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    observations = output / 'host-observation.json'
    host = Sunshine(a.sunshine.resolve(), output / 'private-host', a.base)
    target = subprocess.Popen([str(a.input_window.resolve()), str(observations)])
    store = {'gamestream/v1/local/client_unique_id': b'a183fae159bd0123'}
    evidence = {'kind': 'windows_native_loopback', 'route': 'loopback', 'rounds': []}
    client = sinks = None
    user.FindWindowW.argtypes = [W.LPCWSTR, W.LPCWSTR]
    user.FindWindowW.restype = W.HWND
    user.GetDlgItem.argtypes = [W.HWND, C.c_int]
    user.GetDlgItem.restype = W.HWND
    user.GetWindowRect.argtypes = [W.HWND, C.POINTER(W.RECT)]
    user.SetForegroundWindow.argtypes = [W.HWND]
    def read_observed():
        try:
            return json.loads(observations.read_text())
        except (OSError, ValueError):
            return None
    def click(hwnd):
        rect = W.RECT()
        assert user.GetWindowRect(hwnd, C.byref(rect))
        client.input([{'kind': 'mouse_absolute', 'x': ((rect.left+rect.right)/2)/(width-1), 'y': ((rect.top+rect.bottom)/2)/(height-1),
                       'reference_width': 1280, 'reference_height': 720},
                      {'kind': 'mouse_button', 'button': 'left', 'action': 'down'},
                      {'kind': 'mouse_button', 'button': 'left', 'action': 'up'}])
    try:
        observed = wait_until(read_observed)
        nonce = observed['nonce']
        hwnd = wait_until(lambda: user.FindWindowW('OreachInputRoundtrip', None))
        host.start()
        config = configuration(a.base, host.fingerprint())
        for round_number in (1, 2):
            client = Client(a.protocol.resolve(), store)
            sinks = LiveSinks(a.sinks.resolve(), client, output)
            client.configure(config)
            if round_number == 1:
                pair(client, host, attempt='windows-live-first')
            else:
                client.pair('0000', 'windows-live-restore')
            client.launch()
            sinks.started = time.monotonic()
            client.call('start', client.handle)
            wait_until(lambda: (sinks.poll(), sinks.first)[1])
            user.SetForegroundWindow(hwnd)
            click(user.GetDlgItem(hwnd, 1))
            click(user.GetDlgItem(hwnd, 2))
            expected = 'round' + str(round_number) + '-' + uuid.uuid4().hex[:10]
            # 真实 OS 文本框全选后输入随机串。
            client.input([{'kind': 'key', 'virtual_key': 0x11, 'action': 'down', 'modifiers': 2, 'extended': False, 'non_normalized': False},
                          {'kind': 'key', 'virtual_key': 0x41, 'action': 'down', 'modifiers': 2, 'extended': False, 'non_normalized': False},
                          {'kind': 'key', 'virtual_key': 0x41, 'action': 'up', 'modifiers': 2, 'extended': False, 'non_normalized': False},
                          {'kind': 'key', 'virtual_key': 0x11, 'action': 'up', 'modifiers': 0, 'extended': False, 'non_normalized': False},
                          {'kind': 'utf8_text', 'text': expected}])
            wait_until(lambda: (r := read_observed()) and r['text'] == expected and r['button_clicks'] >= round_number)
            while time.monotonic() - sinks.started < 30:
                sinks.poll()
                time.sleep(.05)
            picture = output / f'live-{round_number}.bmp'
            sinks.readback(picture)
            wait_until(lambda: picture.exists() and picture.stat().st_size > 1000)
            time.sleep(.2)
            ocr = subprocess.run([str(a.tesseract.resolve()), str(picture), 'stdout'], check=True, capture_output=True, text=True).stdout
            normalized = ''.join(ocr.split()).lower()
            assert nonce.lower() in normalized and expected.lower() in normalized, '真实呈现读回未识别到 nonce 与输入文本'
            client.input([{'kind': 'key', 'virtual_key': 0x10, 'action': 'down', 'modifiers': 1, 'extended': False, 'non_normalized': False}])
            wait_until(lambda: (r := read_observed()) and r['keys_down'] > 0)
            client.close()
            wait_until(lambda: (r := read_observed()) and r['keys_down'] == 0 and r['buttons_down'] == 0)
            assert len(set(sinks.presented)) >= 60 and (sinks.first-sinks.started) <= 10 and sinks.played > 0
            evidence['rounds'].append({'round': round_number, 'presented_frames': len(sinks.presented), 'first_frame_ms': (sinks.first-sinks.started)*1000,
                'audio_frames_played': sinks.played, 'decoder_name': sinks.statistics.get('decoder_name'), 'input_expected': expected,
                'input_observed': read_observed(), 'render_readback_ocr': ocr, 'screenshot': picture.name})
            sinks.close()
            client = sinks = None
        evidence.update(cleanup_completed=True, second_connection_succeeded=True, nonce=nonce,
                        source_sha=os.environ.get('GITHUB_SHA'), lock_sha256=hashlib.sha256((root/'third_party/media/upstreams.lock.json').read_bytes()).hexdigest())
        evidence['artifacts'] = {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in output.glob('*.bmp')}
        (output/'live-evidence.json').write_text(json.dumps(evidence, ensure_ascii=False, indent=2), encoding='utf-8')
    finally:
        if client:
            client.close()
        if sinks:
            sinks.close()
        host.stop()
        target.terminate()
        target.wait(timeout=10)


if __name__ == '__main__':
    main()
