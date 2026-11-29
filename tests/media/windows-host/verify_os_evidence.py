# SPDX-License-Identifier: AGPL-3.0-only
"""比较测试窗口的实际 OS 证据；远端截图/呈现证据由 client E2E 另验。"""
import argparse
import json
from pathlib import Path


def verify(before, after, expected_text):
    failures = []
    if before['nonce'] != after['nonce'] or before['pid'] != after['pid']:
        failures.append('证据不属于同一测试窗口')
    for key in ('frame', 'clicks', 'mouse_moves', 'key_down', 'key_up', 'char_events'):
        if after[key] <= before[key]:
            failures.append(f'{key} 没有增长')
    for key in ('wheel_vertical', 'wheel_horizontal'):
        if after[key] == before[key]:
            failures.append(f'{key} 未收到系统事件')
    if expected_text not in after['text']:
        failures.append('Unicode 文本未出现在 OS 文本框')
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
