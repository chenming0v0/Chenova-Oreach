# SPDX-License-Identifier: AGPL-3.0-only
"""真实 Sunshine 原生闭环；loopback 只验本机平台链路，正式路由仍由主代理验收。"""
import argparse
import ctypes as C
from ctypes import wintypes as W
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
import uuid
from live_auto_evidence import (ARTIFACT_NAMES, SCHEMA, STREAM, provenance, round_summary,
                                verify_auto_evidence, verify_round)
from live_geometry import (capture_geometry, readable_layout, text_readback, verify_readback, visible_client)


def wait_until(test, timeout=10):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        value = test()
        if value:
            return value
        time.sleep(.05)
    raise TimeoutError('真实媒体或 OS 输入证据超时')


def screen_input_point(x, y, desktop_width, desktop_height, stream_width, stream_height):
    """把桌面控件中心映射到含留黑区域的视频坐标，供 Sunshine 逆变换。"""
    scale = min(stream_width / desktop_width, stream_height / desktop_height)
    offset_x = (stream_width - desktop_width * scale) / 2
    offset_y = (stream_height - desktop_height * scale) / 2
    return {'kind': 'mouse_absolute',
            'x': (offset_x + x * scale) / stream_width,
            'y': (offset_y + y * scale) / stream_height,
            'reference_width': stream_width, 'reference_height': stream_height}


def redact_ocr_paths(value, paths):
    for path, marker in paths:
        path = str(path)
        if not path:
            continue
        for variant in {path, path.replace('\\', '/'), path.replace('/', '\\')}:
            value = re.sub(re.escape(variant), marker, value, flags=re.IGNORECASE)
    return value


def run_ocr(command, picture, evidence, round_number, runner_paths=()):
    result = subprocess.run(command, check=False, capture_output=True, text=True)
    safe_command = [Path(command[0]).name, picture.name, *command[2:4], '<tessdata>', *command[5:]]
    paths = [(command[0], '<tesseract>'), (command[1], '<input-image>'),
             (command[4], '<tessdata>')]
    paths.extend((path, '<runner-path>') for path in runner_paths)
    diagnostic = {'round': round_number, 'command': safe_command,
                  'returncode': result.returncode, 'input_image': picture.name,
                  'input_image_sha256': hashlib.sha256(picture.read_bytes()).hexdigest(),
                  'stdout': redact_ocr_paths(result.stdout or '', paths),
                  'stderr': redact_ocr_paths(result.stderr or '', paths)}
    evidence.setdefault('ocr_runs', []).append(diagnostic)
    if result.returncode:
        raise subprocess.CalledProcessError(result.returncode, safe_command)
    return result.stdout


def main():
    p = argparse.ArgumentParser()
    for name in ('protocol', 'sinks', 'sunshine', 'input-window', 'tesseract', 'tessdata', 'output'):
        p.add_argument('--' + name, type=Path, required=True)
    p.add_argument('--base', type=int, default=47989)
    a = p.parse_args()
    if os.name != 'nt' or os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('COMPUTERNAME', '').lower() == 'hei1491':
        p.error('只允许真正云端 GitHub Windows 交互 runner')
    run(a)


def run(a):
    # Leptonica 1.85 拒绝 BI_BITFIELDS；legacy BMP 保留原像素并使用 BI_RGB。
    os.environ['SDL_BMP_SAVE_LEGACY_FORMAT'] = '1'
    root = Path(__file__).resolve().parents[3]
    sys.path.insert(0, str(root / 'scripts/media/hosted_desktop'))
    from desktop import desktop_snapshot, place_window, read_desktop_pixel, window_root_at
    desktop = desktop_snapshot()
    layout = readable_layout(desktop, STREAM)
    width, height = desktop['screen_pixels']['width'], desktop['screen_pixels']['height']
    user = C.WinDLL('user32', use_last_error=True)
    user.SetProcessDPIAware()
    sys.path.insert(0, str(root / 'tests/media/protocol'))
    from native_client import Client, configuration
    from sunshine_harness import Sunshine, pair
    from live_sinks import LiveSinks
    output = a.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    observations = output / 'host-observation.json'
    layout_path = output / 'desktop-layout.json'
    layout_path.write_text(json.dumps({'desktop': desktop, 'layout': layout}, indent=2) + '\n', encoding='utf-8')
    host = Sunshine(a.sunshine.resolve(), output / 'private-host', a.base)
    store = {'gamestream/v1/local/client_unique_id': b'a183fae159bd0123'}
    identity = dict(source_sha=os.environ['GITHUB_SHA'], run_id=os.environ['GITHUB_RUN_ID'],
                    run_attempt=os.environ['GITHUB_RUN_ATTEMPT'])
    source = provenance(root, {'oreach_media_client.dll': a.protocol, 'oreach_windows_media.dll': a.sinks,
                               'sunshine.exe': a.sunshine, 'input_roundtrip.exe': a.input_window}, identity)
    evidence = {'kind': 'windows_native_loopback', 'route': 'loopback', 'status': 'running',
                'auto_schema': SCHEMA, 'provenance': source, **identity, 'lock_sha256': source['lock_sha256'],
                'audio_output_driver': os.environ.get('SDL_AUDIODRIVER'),
                'bmp_save_legacy_format': os.environ['SDL_BMP_SAVE_LEGACY_FORMAT'],
                'desktop': desktop, 'window_layout': layout, 'rounds': []}
    client = sinks = target = hwnd = None
    user.FindWindowW.argtypes = [W.LPCWSTR, W.LPCWSTR]
    user.FindWindowW.restype = W.HWND
    user.GetDlgItem.argtypes = [W.HWND, C.c_int]
    user.GetDlgItem.restype = W.HWND
    user.GetWindowRect.argtypes = [W.HWND, C.POINTER(W.RECT)]
    user.SetForegroundWindow.argtypes = [W.HWND]
    user.IsWindow.argtypes = [W.HWND]

    def read_observed():
        try:
            return json.loads(observations.read_text(encoding='utf-8'))
        except (OSError, ValueError):
            return None

    def click(hwnd):
        rect = W.RECT()
        assert user.GetWindowRect(hwnd, C.byref(rect))
        point = screen_input_point((rect.left + rect.right) / 2, (rect.top + rect.bottom) / 2,
                                   width, height, config['options']['width'], config['options']['height'])
        evidence.setdefault('input_points', []).append({
            'stage': evidence['stage'], 'rect': [rect.left, rect.top, rect.right, rect.bottom],
            'event': point})
        client.input([point, {'kind': 'mouse_button', 'button': 'left', 'action': 'down'},
                      {'kind': 'mouse_button', 'button': 'left', 'action': 'up'}])

    try:
        target = subprocess.Popen([str(a.input_window.resolve()), str(observations), str(layout['font_em_pixels'])])
        observed = wait_until(read_observed)
        nonce = observed['nonce']
        hwnd = wait_until(lambda: user.FindWindowW('OreachInputRoundtrip', None))
        target_rect = place_window(hwnd, layout['target_window'])
        user.SetForegroundWindow(hwnd)
        target_state = visible_client(user, hwnd, desktop, window_root_at, read_desktop_pixel)
        evidence['window_layout']['target_actual_rect'] = target_rect
        evidence['window_layout']['target_actual_client'] = target_state['client']
        evidence['window_layout']['target_pixel_probe'] = target_state['pixel']
        host.start()
        config = configuration(a.base, host.fingerprint())
        for round_number in (1, 2):
            client = Client(a.protocol.resolve(), store)
            sinks = LiveSinks(a.sinks.resolve(), client, output, round_number=round_number,
                              config=config, provenance=source, window_rect=layout['renderer_window'])
            client.configure(config)
            sinks.collector.mark('configured', context=dict(config['context']), options=dict(config['options']))
            attempt = 'windows-live-first' if round_number == 1 else 'windows-live-restore'
            if round_number == 1:
                pair(client, host, attempt=attempt)
            else:
                client.pair('0000', attempt)
            sinks.collector.mark('paired', attempt=attempt)
            client.launch()
            sinks.start_client()
            wait_until(lambda: (sinks.poll(), sinks.first)[1])
            # 初始0音量保持到首帧；显式恢复后继续验收真实 WASAPI 消费。
            sinks.set_volume(100)
            user.SetForegroundWindow(hwnd)
            evidence['stage'] = f'round-{round_number}-button'
            click(user.GetDlgItem(hwnd, 1))
            wait_until(lambda: (r := read_observed()) and r['button_clicks'] >= round_number and r['buttons_down'] == 0)
            evidence['stage'] = f'round-{round_number}-editor-focus'
            click(user.GetDlgItem(hwnd, 2))
            wait_until(lambda: (r := read_observed()) and r['editor_focused'] and r['buttons_down'] == 0)
            evidence['stage'] = f'round-{round_number}-text'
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
            current = read_observed()
            assert current and current['nonce'] == nonce and current['text'] == expected
            geometry = capture_geometry(user, hwnd, sinks.window.hwnd, current, desktop,
                                        config['options'], window_root_at, read_desktop_pixel)
            evidence.setdefault('readability', []).append(dict(round=round_number, **geometry))
            picture = output / f'live-{round_number}.bmp'
            sinks.readback(picture)
            wait_until(lambda: picture.exists() and picture.stat().st_size > 1000)
            time.sleep(.2)
            geometry['bitmap'] = verify_readback(picture, geometry)
            evidence['readability'][-1]['bitmap'] = geometry['bitmap']
            # 只 OCR 实际呈现的文字区域，避免读取同机递归镜像的小副本。
            text_picture = output / f'live-{round_number}-text.bmp'
            geometry['ocr_bitmap'] = text_readback(picture, text_picture, geometry['regions'])
            ocr_command = [str(a.tesseract.resolve()), str(text_picture.resolve()), 'stdout',
                           '--tessdata-dir', str(a.tessdata.resolve()), '-l', 'eng', '--psm', '6']
            ocr = run_ocr(ocr_command, text_picture, evidence, round_number,
                          (root, output, os.environ.get('RUNNER_TEMP', '')))
            normalized = ''.join(ocr.split()).lower()
            assert nonce.lower() in normalized and expected.lower() in normalized, '真实呈现读回未识别到 nonce 与输入文本'
            client.input([{'kind': 'key', 'virtual_key': 0x10, 'action': 'down', 'modifiers': 1, 'extended': False, 'non_normalized': False}])
            held = wait_until(lambda: (r := read_observed()) and r['keys_down'] > 0 and r)
            sinks.collector.mark('input_held', observation=held)
            sinks.close_client()
            released = wait_until(lambda: (r := read_observed()) and r['keys_down'] == 0 and r['buttons_down'] == 0 and r)
            sinks.collector.mark('input_released', observation=released)
            sinks.close()
            record = {'round': round_number, **round_summary(sinks.collector, sinks.trace.name),
                'input_expected': expected, 'input_observed': released, 'render_readback_ocr': ocr,
                'screenshot': picture.name,
                'desktop_render_pixel': geometry['renderer']['pixel']}
            evidence['rounds'].append(record)
            verify_round(sinks.collector.records, record, source)
            client = sinks = None
        evidence.update(status='passed', cleanup_completed=True, second_connection_succeeded=True,
                        nonce=nonce, source_sha=os.environ.get('GITHUB_SHA'),
                        run_id=os.environ.get('GITHUB_RUN_ID'),
                        run_attempt=os.environ.get('GITHUB_RUN_ATTEMPT'),
                        lock_sha256=hashlib.sha256((root / 'third_party/media/upstreams.lock.json').read_bytes()).hexdigest())
    except Exception as error:
        evidence['last_os_observation'] = read_observed()
        evidence.update(status='failed', error=str(error), source_sha=os.environ.get('GITHUB_SHA'),
                        run_id=os.environ.get('GITHUB_RUN_ID'), run_attempt=os.environ.get('GITHUB_RUN_ATTEMPT'))
        raise
    finally:
        cleanup_errors = []
        if client:
            try:
                if sinks:
                    sinks.close_client()
                else:
                    client.close()
            except Exception as error:
                cleanup_errors.append('client: ' + str(error))
        if sinks:
            try:
                sinks.close()
            except Exception as error:
                cleanup_errors.append('renderer: ' + str(error))
            finally:
                sinks.save_evidence()
        try:
            host.stop()
        except Exception as error:
            cleanup_errors.append('Sunshine: ' + str(error))
        if target:
            if target.poll() is None:
                target.terminate()
            try:
                target.wait(timeout=10)
            except subprocess.TimeoutExpired:
                target.kill()
                target.wait(timeout=5)
                cleanup_errors.append('OS input window required forced process termination')
        evidence['process_cleanup'] = {
            'sunshine_pid': host.process.pid if host.process else None,
            'sunshine_exited': bool(host.process and host.process.poll() is not None),
            'sunshine_reader_joined': bool(host.reader and not host.reader.is_alive()),
            'input_pid': target.pid if target else None,
            'input_process_exited': bool(target and target.poll() is not None),
            'input_window_alive': bool(hwnd and user.IsWindow(hwnd)),
        }
        if cleanup_errors:
            evidence['cleanup_errors'] = cleanup_errors
            evidence['status'] = 'failed'
        evidence['artifacts'] = {name: hashlib.sha256((output / name).read_bytes()).hexdigest()
                                 for name in ARTIFACT_NAMES if (output / name).is_file()}
        validation_error = None
        if evidence['status'] == 'passed':
            try:
                verify_auto_evidence(evidence, output, source)
            except Exception as error:
                validation_error = error
                evidence.update(status='failed', error=str(error))
        (output / 'live-evidence.json').write_text(
            json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8', newline='\n')
        if validation_error:
            raise validation_error


if __name__ == '__main__':
    main()
