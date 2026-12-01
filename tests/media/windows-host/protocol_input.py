# SPDX-License-Identifier: AGPL-3.0-only
"""协议输入夹具：读取真实窗口证据，通过公共客户端发送输入。"""
import json
import time

from verify_os_evidence import verify


def window_snapshot(path, predicate=lambda _: True, timeout=10, *, stage='window-ready',
                    evidence=None, target=None):
    evidence = evidence if evidence is not None else {}
    evidence['stage'] = stage
    end = time.monotonic() + timeout
    last = None
    read_error = None
    while time.monotonic() < end:
        try:
            last = json.loads(path.read_text(encoding='utf-8'))
        except (FileNotFoundError, PermissionError, json.JSONDecodeError) as error:
            read_error = type(error).__name__
            evidence['last_window_read_error'] = read_error
        else:
            evidence['last_os_observation'] = last
            if target and any(last.get(key) != value for key, value in target.items()):
                raise AssertionError(f'{stage}: 证据不属于目标窗口 pid/hwnd/nonce')
            if predicate(last):
                evidence.setdefault('os_observations', {})[stage] = last
                return last
        time.sleep(.05)
    raise TimeoutError(f'真实 OS 窗口未产生预期证据: stage={stage}, '
                       f'last_text={None if last is None else last.get("text")!r}, '
                       f'read_error={read_error}')


def screen_input_point(rect, display, options):
    """桌面中心先映射到视频留黑坐标，再交给固定 Sunshine 逆变换。"""
    x = (rect['left'] + rect['right']) / 2 - display['x']
    y = (rect['top'] + rect['bottom']) / 2 - display['y']
    width, height = display['width'], display['height']
    if not (0 <= x < width and 0 <= y < height):
        raise AssertionError('测试窗口不在选定显示器，请由 runner 将其移入')
    sw, sh = options['width'], options['height']
    scale = min(sw / width, sh / height)
    return dict(kind='mouse_absolute',
                x=((sw - width * scale) / 2 + x * scale) / sw,
                y=((sh - height * scale) / 2 + y * scale) / sh,
                reference_width=sw, reference_height=sh)


def run_input_checks(send, path, before, display, options, evidence):
    target = {key: before[key] for key in ('pid', 'hwnd', 'nonce')}
    evidence['os_before'] = before
    expected = '云端输入-' + before['nonce'][:8] + '-aa55中中'
    evidence['input_expected'] = expected
    evidence['input_geometry'] = dict(display=display, stream_width=options['width'],
                                      stream_height=options['height'])

    def wait(stage, predicate):
        return window_snapshot(path, predicate, stage=stage, evidence=evidence, target=target)

    def click(stage, rect):
        evidence['stage'] = stage
        point = screen_input_point(rect, display, options)
        evidence.setdefault('input_points', []).append(dict(stage=stage, rect=rect, event=point))
        send([point, dict(kind='mouse_button', button='left', action='down'),
              dict(kind='mouse_button', button='left', action='up')])

    send([dict(kind='mouse_relative', dx=6, dy=3)])
    click('button-click', before['button_screen_rect'])
    button = wait('button-released', lambda v: v['clicks'] > before['clicks']
                  and v['buttons_down'] == 0 and v['focused'])
    click('editor-click', button['text_screen_rect'])
    editor = wait('editor-focused', lambda v: v['editor_focused'] and v['buttons_down'] == 0)
    evidence['stage'] = 'wheel'
    send([dict(kind='wheel', horizontal=120, vertical=120)])
    wait('wheel', lambda v: v['wheel_vertical'] != editor['wheel_vertical']
         and v['wheel_horizontal'] != editor['wheel_horizontal'] and v['editor_focused'])
    key = dict(kind='key', virtual_key=0x10, extended=False, non_normalized=False)
    evidence['stage'] = 'shift-down'
    send([dict(key, action='down', modifiers=1)])
    pressed = wait('shift-down', lambda v: v['key_down'] > editor['key_down']
                   and v['shift_pressed'] and v['editor_focused'])
    evidence['stage'] = 'shift-up'
    send([dict(key, action='up', modifiers=0)])
    wait('shift-up', lambda v: v['key_up'] > pressed['key_up']
         and not v['shift_pressed'] and v['editor_focused'])
    evidence['stage'] = 'unicode-text'
    # 保留随机中文nonce，并固定覆盖连续字符；完整文本一次发送，不靠拆字规避重复消息。
    send([dict(kind='utf8_text', text=expected), dict(kind='release_all')])
    after = wait('unicode-text', lambda v: v['text'] == expected and v['editor_focused']
                 and not v['shift_pressed'] and v['buttons_down'] == 0)
    evidence['os_after'] = after
    return verify(before, after, expected)
