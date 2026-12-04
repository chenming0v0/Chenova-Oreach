# SPDX-License-Identifier: AGPL-3.0-only
"""纯 Python 的 live 编排模型；所有 Win32、DLL、子进程和 OCR 都被替换。"""
import ctypes as C
from ctypes import wintypes as W
import json
from pathlib import Path
import struct
from types import SimpleNamespace
from unittest.mock import patch

from test_live_auto import AutoTest, Client, ENV_IDENTITY, Function
import live_auto_evidence as auto
import live_geometry as geometry
import live_sinks
import native_client
import run_live_cloud as live
import sunshine_harness


def snapshot(width=1024, height=768, work_height=728):
    return dict(screen_pixels=dict(width=width, height=height),
                work_area=dict(left=0, top=0, right=width, bottom=work_height))


def observation(layout, text='round1-0123456789'):
    target = layout['target_window']
    font = layout['font_em_pixels']
    def region(top, value, margin=0):
        return dict(client=dict(left=target['left'] + 20, top=target['top'] + top,
                                width=target['width'] - 40, height=100),
                    text_width=len(value) * font * .55, line_height=font * 1.3,
                    first_char_x=margin, right_margin=margin)
    nonce = 'oreach-0123456789abcdef'
    return dict(nonce=nonce, text=text, ticks=900, button_clicks=0, keys_down=0,
                buttons_down=0, editor_focused=False,
                presentation=dict(font_em_pixels=font, font_face='mock-font', x_height=font * .52,
                                  nonce=region(8, nonce), input=region(112, text, 2)))


def model_bmp(path, width, height):
    """空白像素仅用于文件格式模型，不是媒体或 OCR 成功证据。"""
    pixels = bytes(width * height * 4)
    header = struct.pack('<2sIHHI', b'BM', 54 + len(pixels), 0, 0, 54)
    header += struct.pack('<IiiHHIIiiII', 40, width, height, 1, 32, 0, len(pixels), 0, 0, 0, 0)
    path.write_bytes(header + pixels)


class MockRun:
    def __init__(self, snapshot_value=None, fault=None):
        self.fixture = AutoTest('test_actual_options_and_initial_volume')
        self.fixture.setUp()
        self.clock, self.dll = self.fixture.clock, self.fixture.dll
        self.clock.monotonic = lambda: self.clock.now / 1e9
        self.snapshot = snapshot_value or snapshot()
        self.layout = geometry.readable_layout(self.snapshot, auto.STREAM)
        self.observed = observation(self.layout, '')
        self.fault, self.clients, self.ocr_calls, self.input_calls = fault, [], [], []
        self.rects, self.alive = {}, set()
        self.directory = self.fixture.output / 'run'
        self.args = SimpleNamespace(protocol=self.fixture.runtime['oreach_media_client.dll'],
                                    sinks=self.fixture.runtime['oreach_windows_media.dll'],
                                    sunshine=self.fixture.runtime['sunshine.exe'],
                                    input_window=self.fixture.runtime['input_roundtrip.exe'],
                                    tesseract=self.fixture.output / 'mock-tesseract.txt',
                                    tessdata=self.fixture.output / 'mock-tessdata',
                                    output=self.directory, base=47989)
        self.patches = []
        self.user = SimpleNamespace()
        calls = dict(SetProcessDPIAware=lambda: 1, FindWindowW=lambda *_: 2001,
                     GetDlgItem=lambda _, number: 2001 + number,
                     SetForegroundWindow=lambda *_: 1, IsWindow=lambda hwnd: hwnd in self.alive,
                     GetClientRect=self.client_rect, ClientToScreen=self.to_screen, GetWindowRect=self.window_rect)
        for name, call in calls.items():
            setattr(self.user, name, Function(call))

    def client_rect(self, hwnd, pointer):
        rect = C.cast(pointer, C.POINTER(W.RECT)).contents
        value = self.rects[hwnd]
        rect.left = rect.top = 0
        rect.right, rect.bottom = value['width'], value['height']
        return 1

    def to_screen(self, hwnd, pointer):
        point = C.cast(pointer, C.POINTER(W.POINT)).contents
        point.x += self.rects[hwnd]['left']
        point.y += self.rects[hwnd]['top']
        return 1

    def window_rect(self, hwnd, pointer):
        rect = C.cast(pointer, C.POINTER(W.RECT)).contents
        value = self.rects[hwnd]
        rect.left, rect.top = value['left'], value['top']
        rect.right, rect.bottom = rect.left + value['width'], rect.top + value['height']
        return 1

    def place(self, hwnd, rect):
        self.rects[hwnd] = dict(rect)
        self.alive.add(hwnd)
        self.rects[2002] = dict(left=rect['left'] + 20, top=rect['top'] + 224, width=500, height=36)
        self.rects[2003] = self.observed['presentation']['input']['client']
        return dict(left=rect['left'], top=rect['top'], right=rect['left'] + rect['width'], bottom=rect['top'] + rect['height'])

    def root_at(self, x, y):
        for hwnd in (2001, *[key for key in self.rects if key < 2000 and key in self.alive]):
            rect = self.rects[hwnd]
            if rect['left'] <= x < rect['left'] + rect['width'] and rect['top'] <= y < rect['top'] + rect['height']:
                return hwnd
        return 0

    def save(self):
        (self.directory / 'host-observation.json').write_text(json.dumps(self.observed), encoding='utf-8')

    def __enter__(self):
        import sys
        sys.path.insert(0, str(live.Path(live.__file__).resolve().parents[3] / 'scripts/media/hosted_desktop'))
        import desktop
        world = self

        class Process:
            pid = 301
            stopped = False
            def poll(self): return 0 if self.stopped else None
            def terminate(self):
                self.stopped = True
                world.alive.discard(2001)
            def wait(self, **_): return 0

        class Host:
            def __init__(self, *_):
                self.process = Process()
                self.process.pid = 300
                self.reader = SimpleNamespace(is_alive=lambda: not self.process.stopped)
            def start(self): pass
            def fingerprint(self): return 'mock-fingerprint'
            def stop(self): self.process.terminate()

        class Protocol(Client):
            def __init__(self, *_):
                super().__init__(101 + len(world.clients), world.dll)
                world.clients.append(self)
            def configure(self, config): self.config = config
            def launch(self): pass
            def pair(self, *_): pass
            def input(self, events):
                world.input_calls.append(events)
                for event in events:
                    if event['kind'] == 'mouse_button' and event['action'] == 'up':
                        if not world.observed['editor_focused']:
                            world.observed['button_clicks'] += 1
                        world.observed['editor_focused'] = True
                    elif event['kind'] == 'utf8_text':
                        world.observed['text'] = event['text']
                        world.observed['presentation']['input']['text_width'] = len(event['text']) * world.layout['font_em_pixels'] * .55
                    elif event['kind'] == 'key' and event['virtual_key'] == 0x10:
                        world.observed['keys_down'] = 1
                world.save()
            def close(self):
                super().close()
                world.observed.update(keys_down=0, buttons_down=0)
                world.save()

        class Window:
            def __init__(self, rect):
                self.hwnd = 1000 + len(world.clients)
                world.rects[self.hwnd] = rect
                world.alive.add(self.hwnd)
            def close(self):
                world.alive.discard(self.hwnd)
                return dict(thread_joined=True, hwnd_alive=False)

        class Sinks(live_sinks.LiveSinks):
            delivered = False
            def poll(self):
                super().poll()
                index, pts = (1 << 40) + 100, (1 << 50) + 200
                if self.first is None:
                    world.dll.emit(5, index, pts)
                    world.dll.emit(6, index, pts)
                elif not self.delivered:
                    for i in range(1, 60):
                        world.dll.emit(5, index + i, pts + i * 33333)
                        world.dll.emit(6, index + i, pts + i * 33333)
                    self.client.final = dict(frames_received=60, frames_decoded=60, frames_presented=60,
                        video_packets_dropped=0, decoder_name='moonlight-h264-software',
                        last_presented_pts_us=pts + 59 * 33333, last_presented_monotonic_us=world.clock.now // 1000,
                        audio_frames_played=8192, audio_source='sdl_device_callback')
                    world.dll.emit(8, payload=self.client.final)
                    world.dll.emit(7, value=8192)
                    self.delivered = True
            def readback(self, path):
                rect = world.rects[self.window.hwnd]
                size = (784, 353) if world.fault == 'old-readback' else (rect['width'], rect['height'])
                model_bmp(path, *size)
            def close(self):
                super().close()
                world.observed['editor_focused'] = False

        def popen(command):
            # run_live_cloud 按解析后的实际路径启动；云端 TEMP 可能是 8.3 短路径，两侧都先解析再比较。
            expected = [str(self.args.input_window.resolve()), str((self.directory / 'host-observation.json').resolve()),
                        str(self.layout['font_em_pixels'])]
            if command != expected:
                raise AssertionError(f'输入窗口命令不符：{command} != {expected}')
            self.place(2001, self.layout['target_window'])
            if self.fault == 'small-font':
                self.observed['presentation'].update(font_em_pixels=28, x_height=14)
            if self.fault == 'clipped-nonce':
                self.observed['presentation']['nonce']['text_width'] = 2000
            self.save()
            return Process()

        def ocr(command, **_):
            self.ocr_calls.append(command)
            text = self.observed['nonce'] + ' ' + self.observed['text']
            if self.fault == 'empty-ocr': text = ''
            if self.fault == 'partial-ocr': text = text[:-1]
            return SimpleNamespace(returncode=0, stdout=text, stderr='mock OCR')

        replacements = (patch.object(live, 'os', SimpleNamespace(environ=dict(ENV_IDENTITY))),
            patch.object(live, 'time', self.clock), patch.object(live.C, 'WinDLL', return_value=self.user),
            patch.object(live.subprocess, 'Popen', side_effect=popen), patch.object(live.subprocess, 'run', side_effect=ocr),
            patch.object(desktop, 'desktop_snapshot', return_value=self.snapshot), patch.object(desktop, 'place_window', side_effect=self.place),
            patch.object(desktop, 'window_root_at', side_effect=self.root_at), patch.object(desktop, 'read_desktop_pixel', return_value=0xffffff),
            patch.object(native_client, 'Client', Protocol), patch.object(sunshine_harness, 'Sunshine', Host),
            patch.object(sunshine_harness, 'pair', return_value=None), patch.object(live_sinks, 'NativeWindow', Window),
            patch.object(live_sinks, 'LiveSinks', Sinks))
        for replacement in replacements:
            replacement.start()
            self.patches.append(replacement)
        return self

    def __exit__(self, *_):
        for replacement in reversed(self.patches): replacement.stop()
        self.fixture.doCleanups()

    def result(self):
        return json.loads((self.directory / 'live-evidence.json').read_text(encoding='utf-8'))
