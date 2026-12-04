# SPDX-License-Identifier: AGPL-3.0-only
"""只运行 Python 文件和 mock；空白 BMP/模拟 OCR 不代表真实媒体验收。"""
import copy
import ctypes as C
import hashlib
import os
from pathlib import Path
import queue
import struct
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import live_auto_evidence as auto
import live_geometry as geometry
import live_sinks
import run_live_cloud as live
from live_readability_mocks import MockRun, Function, model_bmp, observation, snapshot


class ReadabilityTest(unittest.TestCase):
    def test_exact_failed_geometry(self):
        mapping = geometry.transform(snapshot()['screen_pixels'], auto.STREAM, dict(width=784, height=353))
        self.assertEqual(mapping['capture_scale'], .9375)
        self.assertEqual(mapping['capture'], dict(left=160, top=0, width=960, height=720))
        self.assertEqual(mapping['viewport'], dict(left=78, top=0, width=628, height=353))
        self.assertAlmostEqual(mapping['scale_y'], 353 / 768)
        self.assertAlmostEqual(28 * mapping['scale_y'], 12.869791666666668)
        # BMP 中桌面左右边界约156/627，与源桌面留黑和客户端viewport共同推得的范围相符。
        self.assertAlmostEqual(mapping['offset_x'], 156.5)

    def test_real_layout_bounds_and_full_string_pixel_floor(self):
        for width, height, work in ((1024, 768, 728), (940, 700, 676), (1280, 720, 680), (1920, 1080, 1040)):
            with self.subTest(screen=(width, height)):
                desktop = snapshot(width, height, work)
                layout = geometry.readable_layout(desktop, auto.STREAM)
                target, renderer = layout['target_window'], layout['renderer_window']
                self.assertLessEqual(target['top'] + target['height'], renderer['top'])
                self.assertEqual(renderer['top'] + renderer['height'], work - 12)
                result = geometry.text_geometry(observation(layout), desktop['screen_pixels'], auto.STREAM, renderer)
                self.assertGreaterEqual(result['presented_em_pixels'], 36)
                self.assertGreaterEqual(result['presented_x_height'], 18)
                self.assertGreaterEqual(result['encoded_em_pixels'], 32)
                for region in result['regions'].values():
                    self.assertLess(region['text_width'], region['width'])
                    self.assertGreaterEqual(region['left'], 0)
                    self.assertLessEqual(region['left'] + region['width'], renderer['width'])

    def test_old_font_clipping_scrolling_and_line_height_fail(self):
        desktop = snapshot()
        layout = geometry.readable_layout(desktop, auto.STREAM)
        for fault in ('old-font', 'small-x', 'nonce-width', 'input-width', 'scroll', 'height'):
            value = observation(layout)
            font = value['presentation']
            if fault == 'old-font': font['font_em_pixels'] = 28
            elif fault == 'small-x': font['x_height'] = 10
            elif fault in ('nonce-width', 'input-width'): font[fault.split('-')[0]]['text_width'] = 2000
            elif fault == 'scroll': font['input']['first_char_x'] = -30
            else: font['input']['line_height'] = 200
            with self.subTest(fault=fault), self.assertRaises(ValueError):
                geometry.text_geometry(value, desktop['screen_pixels'], auto.STREAM, layout['renderer_window'])

    def test_input_coordinates_follow_actual_control_bounds(self):
        for desktop, x, y in ((snapshot(), 375, 251), (snapshot(), 512, 168), (snapshot(1280, 720, 680), 640, 180)):
            screen = desktop['screen_pixels']
            point = live.screen_input_point(x, y, screen['width'], screen['height'], 1280, 720)
            scale = min(1280 / screen['width'], 720 / screen['height'])
            self.assertAlmostEqual((point['x'] * 1280 - (1280 - screen['width'] * scale) / 2) / scale, x)
            self.assertAlmostEqual((point['y'] * 720 - (720 - screen['height'] * scale) / 2) / scale, y)
            self.assertEqual((point['reference_width'], point['reference_height']), (1280, 720))

    def test_client_size_option_uses_actual_native_window_call(self):
        for borderless, expected in ((True, 0x90000000), (False, 0x10CF0000)):
            calls = []
            user = SimpleNamespace(DefWindowProcW=Function(lambda *_: 0), RegisterClassW=Function(lambda *_: 1),
                CreateWindowExW=Function(lambda *args: (calls.append(args), (1 << 40) + 99)[1]),
                GetMessageW=Function(lambda *_: 0), PostQuitMessage=Function(lambda *_: None))
            kernel = SimpleNamespace(GetModuleHandleW=Function(lambda *_: 123))
            window = live_sinks.NativeWindow.__new__(live_sinks.NativeWindow)
            window.rect = dict(left=12, top=296, width=1000, height=420, borderless=borderless)
            window.messages = queue.Queue()
            with patch.object(C, 'WinDLL', side_effect=[user, kernel], create=True), patch.object(C, 'WINFUNCTYPE', C.CFUNCTYPE, create=True):
                window._run()
            self.assertEqual(calls[0][3:8], (expected, 12, 296, 1000, 420))
            self.assertGreater(window.messages.get_nowait(), 1 << 32)
            self.assertIs(user.DefWindowProcW.restype, C.c_ssize_t)

    def test_bmp_is_read_only_and_must_match_actual_client(self):
        with tempfile.TemporaryDirectory(dir=os.environ.get('OREACH_PYTHON_TEST_TMP')) as directory:
            path = Path(directory) / 'model.bmp'
            model_bmp(path, 1000, 420)
            before = hashlib.sha256(path.read_bytes()).hexdigest()
            self.assertEqual(geometry.verify_readback(path, dict(surface=dict(width=1000, height=420)))['height'], 420)
            self.assertEqual(hashlib.sha256(path.read_bytes()).hexdigest(), before)
            with self.assertRaisesRegex(ValueError, '尺寸'):
                geometry.verify_readback(path, dict(surface=dict(width=784, height=353)))
            value = bytearray(path.read_bytes())
            struct.pack_into('<I', value, 30, 3)
            path.write_bytes(value)
            with self.assertRaisesRegex(ValueError, 'BMP'):
                geometry.inspect_bmp(path)

    def test_actual_run_keeps_two_rounds_and_strict_ocr(self):
        with MockRun() as world:
            live.run(world.args)
            result = world.result()
            self.assertEqual(result['status'], 'passed')
            self.assertEqual(len(result['rounds']), 2)
            self.assertEqual(len(result['readability']), 2)
            self.assertNotEqual(result['rounds'][0]['input_expected'], result['rounds'][1]['input_expected'])
            self.assertEqual(len(world.ocr_calls), 2)
            for number, (record, readable, command) in enumerate(zip(result['rounds'], result['readability'], world.ocr_calls), 1):
                # 云端 TEMP 是 8.3 短路径；run_live_cloud 传入的是 resolve() 后的实际路径。
                self.assertEqual(command[2:], ['stdout', '--tessdata-dir', str(world.args.tessdata.resolve()),
                                                '-l', 'eng', '--psm', '6'])
                self.assertGreaterEqual(record['duration_seconds'], 30)
                self.assertGreaterEqual(record['presented_frames'], 60)
                self.assertLessEqual(record['first_frame_ms'], 10000)
                self.assertEqual(readable['bitmap']['width'], 1000)
                self.assertEqual(readable['bitmap']['height'], 420)
                self.assertGreaterEqual(readable['presented_x_height'], 18)
                self.assertEqual(record['input_observed']['button_clicks'], number)
                self.assertEqual(record['input_expected'], record['input_observed']['text'])
                self.assertEqual(record['input_observed']['keys_down'], 0)
                self.assertEqual(record['binding']['context']['struct_size'], 32)
            self.assertEqual([args[2] for name, args in world.dll.calls if name == 'volume'], [0, 100, 0, 100])
            self.assertTrue(result['process_cleanup']['input_process_exited'])
            self.assertFalse(result['process_cleanup']['input_window_alive'])

    def test_actual_run_rejects_original_size_and_small_or_clipped_text(self):
        for fault in ('old-readback', 'small-font', 'clipped-nonce'):
            with self.subTest(fault=fault), MockRun(fault=fault) as world:
                with self.assertRaises(ValueError): live.run(world.args)
                result = world.result()
                self.assertEqual(result['status'], 'failed')
                self.assertEqual(len(world.ocr_calls), 0)
                self.assertIn('presentation', result['last_os_observation'])
                self.assertTrue(result['process_cleanup']['input_process_exited'])

    def test_actual_run_rejects_empty_or_incomplete_ocr_despite_exact_os_text(self):
        for fault in ('empty-ocr', 'partial-ocr'):
            with self.subTest(fault=fault), MockRun(fault=fault) as world:
                with self.assertRaisesRegex(AssertionError, '未识别'): live.run(world.args)
                result = world.result()
                self.assertEqual(result['status'], 'failed')
                self.assertEqual(len(world.ocr_calls), 1)
                self.assertTrue(result['last_os_observation']['text'].startswith('round1-'))
                self.assertEqual(result['rounds'], [])

    def test_actual_capture_rejects_occlusion_and_overlap(self):
        with MockRun() as world:
            world.place(2001, world.layout['target_window'])
            world.rects[1001] = world.layout['renderer_window']
            value = observation(world.layout)
            with self.assertRaisesRegex(RuntimeError, '遮挡'):
                geometry.capture_geometry(world.user, 2001, 1001, value, world.snapshot, auto.STREAM, lambda *_: 0, lambda *_: 0)
            world.rects[1001] = dict(world.layout['renderer_window'], top=100)
            with self.assertRaisesRegex(ValueError, '重叠'):
                geometry.capture_geometry(world.user, 2001, 1001, value, world.snapshot, auto.STREAM,
                    lambda x, y: 2001 if y < 284 else 1001, lambda *_: 0)

    def test_source_hash_set_covers_new_geometry_and_actual_fixture(self):
        paths = ('tests/media/windows-client/live_geometry.py', 'tests/media/windows-client/input_roundtrip.cpp',
                 'scripts/media/hosted_desktop/desktop.py', 'engine/client/windows/compat/streaming/streamutils.h')
        with MockRun() as world:
            live.run(world.args)
            result = world.result()
            for name in paths:
                self.assertIn(name, result['provenance']['sources'])
                changed = copy.deepcopy(result)
                changed['provenance']['sources'][name] = '0' * 64
                with self.assertRaisesRegex(ValueError, '来源/hash'):
                    auto.verify_auto_evidence(changed, world.directory, result['provenance'])
            self.assertEqual(set(result['provenance']['sources']), set(auto.SOURCE_PATHS))
            self.assertEqual(set(result['artifacts']), set(auto.ARTIFACT_NAMES))

    def test_local_guard_cannot_enter_run(self):
        arguments = ['run_live_cloud.py']
        for name in ('protocol', 'sinks', 'sunshine', 'input-window', 'tesseract', 'tessdata', 'output'):
            arguments += ['--' + name, 'file-only-model']
        with patch.object(live.sys, 'argv', arguments), patch.object(live, 'os', SimpleNamespace(name='nt', environ={'COMPUTERNAME': 'hei1491'})), patch.object(live, 'run') as run:
            with self.assertRaises(SystemExit): live.main()
            run.assert_not_called()


if __name__ == '__main__':
    unittest.main(verbosity=2)
