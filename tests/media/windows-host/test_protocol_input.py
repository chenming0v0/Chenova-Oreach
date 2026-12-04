# SPDX-License-Identifier: AGPL-3.0-only
"""纯内存回归；不加载DLL、不调用Win32、不启动进程或媒体。"""
import copy
import itertools
import json
import math
import unittest
from unittest.mock import patch

import protocol_input as subject
from verify_os_evidence import verify

DISPLAY = dict(x=0, y=0, width=1024, height=768)
OPTIONS = dict(width=1280, height=720)


def initial_window():
    # 云端46734165393/1的真实窗口身份与控件位置；计数从空输入基线开始建模。
    return dict(pid=5276, hwnd=524668, nonce='6235fd558b9cfaaf4891c760f1028f5c', frame=3,
                clicks=0, mouse_moves=0, key_down=0, key_up=0, char_events=0, char_units=0,
                text='', wheel_vertical=0, wheel_horizontal=0, focused=True,
                editor_focused=False, foreground_hwnd=524668, buttons_down=0,
                shift_pressed=False, keyboard_messages=[], trace_truncated=False,
                button_screen_rect=dict(left=60, top=203, right=320, bottom=263),
                text_screen_rect=dict(left=60, top=293, right=920, bottom=363))


def host_point(event, display=DISPLAY, options=OPTIONS):
    # 自有native lround → common-c参考尺寸减1 → Sunshine留黑逆变换。
    sw, sh = options['width'], options['height']
    scale = min(sw / display['width'], sh / display['height'])
    xy = []
    for axis, size, video, desktop, offset in (
            ('x', event['reference_width'], sw, display['width'], display['x']),
            ('y', event['reference_height'], sh, display['height'], display['y'])):
        wire = math.floor(event[axis] * (size - 1) + .5)
        black = (video - desktop * scale) / 2
        scaled = min(max(wire * video / (size - 1), black), video - black)
        xy.append((scaled - black) / scale + offset)
    return xy


class Clock:
    def __init__(self):
        self.now = 0

    def monotonic(self):
        return self.now

    def sleep(self, duration):
        self.now += duration


class WindowModel:
    def __init__(self, clock, fault=None, coalesce=True):
        self.clock, self.fault, self.coalesce = clock, fault, coalesce
        self.state = initial_window()
        self.events = []
        self.pointer = [0, 0]
        self.release_at = None

    def read_text(self, encoding):
        if self.fault == 'missing':
            raise FileNotFoundError('window-current.json')
        if self.release_at is not None and self.clock.now >= self.release_at:
            self.state['buttons_down'] = 0
            self.release_at = None
        self.state['frame'] += 1
        return json.dumps(self.state)

    def send(self, events):
        self.events.extend(copy.deepcopy(events))
        state = self.state
        for event in events:
            kind = event['kind']
            if kind in ('mouse_absolute', 'mouse_relative'):
                state['mouse_moves'] += 1
                if kind == 'mouse_absolute':
                    self.pointer = host_point(event)
            elif kind == 'mouse_button':
                if event['action'] == 'up':
                    self.release_at = self.clock.now + (20 if self.fault == 'held-button' else .35)
                    continue
                state['buttons_down'] = 1
                for name in ('button', 'text'):
                    rect = state[name + '_screen_rect']
                    hit = rect['left'] <= self.pointer[0] < rect['right'] and rect['top'] <= self.pointer[1] < rect['bottom']
                    if hit and name == 'button' and self.fault != 'no-click':
                        state['clicks'] += 1
                    if hit and name == 'text':
                        state['editor_focused'] = self.fault != 'unfocused'
            elif kind == 'wheel':
                state['wheel_vertical'] += event['vertical']
                state['wheel_horizontal'] += event['horizontal']
            elif kind == 'key':
                action = event['action']
                if self.fault == 'no-key-' + action:
                    continue
                state['key_' + action] += 1
                state['shift_pressed'] = action == 'down'
                state['keyboard_messages'].append(dict(message=0x100 if action == 'down' else 0x101,
                                                        wparam=0x10, lparam=1, repeat=1))
            elif kind == 'utf8_text':
                text = event['text']
                groups = [(c, len(list(g))) for c, g in itertools.groupby(text)] if self.coalesce else [(c, 1) for c in text]
                for character, repeats in groups:
                    state['key_down'] += 1
                    state['char_events'] += 1
                    state['char_units'] += repeats
                    state['keyboard_messages'].append(dict(message=0x102, wparam=ord(character),
                                                            lparam=repeats, repeat=repeats))
                    state['text'] += character * (1 if self.fault == 'old-repeat-handler' else repeats)
                state['key_up'] += len(text)


class InputChecksTest(unittest.TestCase):
    def exercise(self, fault=None, coalesce=True):
        clock = Clock()
        model = WindowModel(clock, fault, coalesce)
        evidence = {}
        before = copy.deepcopy(model.state)
        with patch.object(subject, 'time', clock):
            result = subject.run_input_checks(model.send, model, before, DISPLAY, OPTIONS, evidence)
        return result, evidence, model, clock

    def test_complete_input_with_coalesced_characters(self):
        result, evidence, model, clock = self.exercise()
        self.assertEqual(result['status'], 'passed')
        self.assertGreater(clock.now, .4)
        expected = '云端输入-6235fd55-aa55中中'
        self.assertEqual(model.state['text'], expected)
        texts = [e['text'] for e in model.events if e['kind'] == 'utf8_text']
        self.assertEqual(texts, [expected])
        self.assertEqual(len(expected.encode('utf-8')), 32)
        self.assertGreater(model.state['char_units'], model.state['char_events'])
        self.assertFalse(evidence['os_observations']['shift-up']['shift_pressed'])
        self.assertEqual(evidence['os_observations']['shift-up']['char_events'], 0)
        self.assertEqual(model.events[-1]['kind'], 'release_all')

    def test_unmerged_characters_also_pass(self):
        result, _, model, _ = self.exercise(coalesce=False)
        self.assertEqual(result['status'], 'passed')
        self.assertEqual(model.state['char_units'], model.state['char_events'])

    def test_real_failure_shape_remains_failure(self):
        with self.assertRaisesRegex(TimeoutError, 'unicode-text'):
            self.exercise('old-repeat-handler')

    def test_waits_fail_at_real_stage(self):
        for fault, stage in [('no-click', 'button-released'), ('held-button', 'button-released'),
                             ('unfocused', 'editor-focused'), ('no-key-down', 'shift-down'),
                             ('no-key-up', 'shift-up'), ('missing', 'button-released')]:
            with self.subTest(fault=fault):
                clock, evidence = Clock(), {}
                model = WindowModel(clock, fault)
                with patch.object(subject, 'time', clock), self.assertRaisesRegex(TimeoutError, stage):
                    subject.run_input_checks(model.send, model, copy.deepcopy(model.state), DISPLAY, OPTIONS, evidence)
                self.assertLess(clock.now, 12)
                self.assertEqual(evidence['stage'], stage)
                self.assertFalse(any(e['kind'] == 'utf8_text' for e in model.events))
                if fault == 'missing':
                    self.assertEqual(evidence['last_window_read_error'], 'FileNotFoundError')
                else:
                    self.assertIn('last_os_observation', evidence)

    def test_wrong_window_identity_is_rejected(self):
        for key in ('pid', 'hwnd', 'nonce'):
            with self.subTest(key=key):
                clock, evidence = Clock(), {}
                model = WindowModel(clock)
                identity = {name: model.state[name] for name in ('pid', 'hwnd', 'nonce')}
                identity[key] = 'different'
                with patch.object(subject, 'time', clock), self.assertRaisesRegex(AssertionError, '目标窗口'):
                    subject.window_snapshot(model, target=identity, evidence=evidence)
                self.assertEqual(evidence['last_os_observation']['pid'], 5276)

    def test_partial_file_is_retried_within_deadline(self):
        clock, evidence = Clock(), {}
        path = unittest.mock.Mock()
        path.read_text.side_effect = ['{', PermissionError(), json.dumps(initial_window())]
        with patch.object(subject, 'time', clock):
            result = subject.window_snapshot(path, evidence=evidence)
        self.assertEqual(result['pid'], 5276)
        self.assertEqual(clock.now, .1)

    def test_mapping_matches_fixed_protocol(self):
        for display in (DISPLAY, dict(x=-1920, y=0, width=1920, height=1080),
                        dict(x=0, y=100, width=768, height=1024)):
            for fx, fy in ((.1, .2), (.5, .5), (.9, .8)):
                x, y = display['x'] + display['width'] * fx, display['y'] + display['height'] * fy
                rect = dict(left=x - 2, right=x + 2, top=y - 2, bottom=y + 2)
                point = subject.screen_input_point(rect, display, OPTIONS)
                actual = host_point(point, display)
                self.assertAlmostEqual(actual[0], x, delta=2)
                self.assertAlmostEqual(actual[1], y, delta=2)
        with self.assertRaisesRegex(AssertionError, '不在选定显示器'):
            subject.screen_input_point(dict(left=-100, right=-50, top=10, bottom=20), DISPLAY, OPTIONS)

    def test_verifier_rejects_missing_or_wrong_observations(self):
        _, evidence, _, _ = self.exercise()
        before, after = evidence['os_before'], evidence['os_after']
        expected = evidence['input_expected']
        changes = dict(pid=0, hwnd=0, nonce='wrong', editor_focused=False, foreground_hwnd=0,
                       buttons_down=1, shift_pressed=True, text=expected[:-1],
                       keyboard_messages=[], trace_truncated=True, char_units=1)
        changes.update({key: before[key] for key in ('frame', 'clicks', 'mouse_moves', 'key_down',
                                                     'key_up', 'char_events', 'wheel_vertical', 'wheel_horizontal')})
        for key, value in changes.items():
            with self.subTest(key=key), self.assertRaises(ValueError):
                verify(before, dict(after, **{key: value}), expected)
        for key in ('keyboard_messages', 'char_units', 'editor_focused'):
            broken = copy.deepcopy(after)
            del broken[key]
            with self.subTest(missing=key), self.assertRaises(KeyError):
                verify(before, broken, expected)

    def test_text_cannot_replace_raw_character_evidence(self):
        _, evidence, _, _ = self.exercise()
        for change in ('repeat', 'lparam', 'wparam', 'drop'):
            after = copy.deepcopy(evidence['os_after'])
            message = next(m for m in after['keyboard_messages'] if m['message'] == 0x102 and m['repeat'] > 1)
            if change == 'drop':
                after['keyboard_messages'].remove(message)
            else:
                message[change] -= 1
            with self.subTest(change=change), self.assertRaises(ValueError):
                verify(evidence['os_before'], after, evidence['input_expected'])


if __name__ == '__main__':
    unittest.main(verbosity=2)
