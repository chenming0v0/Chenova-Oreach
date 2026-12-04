# SPDX-License-Identifier: AGPL-3.0-only
"""比较测试窗口的实际 OS 证据；远端截图/呈现证据由 client E2E 另验。"""
import argparse
import json
from pathlib import Path


def verify(before, after, expected_text):
    failures = []
    if any(before[key] != after[key] for key in ('nonce', 'pid', 'hwnd')):
        failures.append('证据不属于同一测试窗口')
    for key in ('frame', 'clicks', 'mouse_moves', 'key_down', 'key_up', 'char_events'):
        if after[key] <= before[key]:
            failures.append(f'{key} 没有增长')
    for key in ('wheel_vertical', 'wheel_horizontal'):
        if after[key] == before[key]:
            failures.append(f'{key} 未收到系统事件')
    if after['text'] != expected_text:
        failures.append('Unicode 文本未完整出现在 OS 文本框')
    if (not after['editor_focused'] or after['foreground_hwnd'] != after['hwnd']
            or after['buttons_down'] != 0 or after['shift_pressed']):
        failures.append('目标文本区域未聚焦或输入未释放')
    messages = after['keyboard_messages']
    initial = before['keyboard_messages']
    if before['trace_truncated'] or after['trace_truncated'] or messages[:len(initial)] != initial:
        failures.append('窗口原始键盘消息缺失或被截断')
    characters = [m for m in messages[len(initial):] if m['message'] == 0x0102]
    if any(m['repeat'] < 1 or m['repeat'] != (m['lparam'] & 0xffff) for m in characters):
        failures.append('WM_CHAR 重复次数与原始lParam不符')
    units = [m['wparam'] for m in characters for _ in range(m['repeat'])]
    expected_bytes = expected_text.encode('utf-16-le')
    expected_units = [int.from_bytes(expected_bytes[i:i + 2], 'little')
                      for i in range(0, len(expected_bytes), 2)]
    if (units != expected_units or after['char_units'] - before['char_units'] != len(expected_units)
            or after['char_events'] - before['char_events'] != len(characters)):
        failures.append('真实WM_CHAR消息重放与完整UTF-16文本不符')
    if failures:
        raise ValueError('；'.join(failures))
    return {'scope': 'windows_os_input_only', 'nonce': after['nonce'], 'input_observed': after,
            'input_expected': {'text': expected_text}, 'status': 'passed'}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--before', required=True, type=Path)
    parser.add_argument('--after', required=True, type=Path)
    parser.add_argument('--expected-text', required=True)
    parser.add_argument('--output', required=True, type=Path)
    args = parser.parse_args()
    result = verify(json.loads(args.before.read_text(encoding='utf-8')), json.loads(args.after.read_text(encoding='utf-8')), args.expected_text)
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print('Verified actual OS input evidence')


if __name__ == '__main__':
    main()
