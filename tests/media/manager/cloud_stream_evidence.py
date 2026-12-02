# SPDX-License-Identifier: AGPL-3.0-only
"""检查真实认证 ACK 的关闭结果和发送字节。"""
import base64
import json
import os
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / 'tests/media/windows-host'))
from stream_change_evidence import read_ack_capture


def main(output):
    if (output / 'default-disabled').exists():
        raise ValueError('默认关闭测试产生了采集目录')
    fault = json.loads((output / 'ack-writer-faults/queue-overflow.closed.json').read_bytes())
    if fault['status'] != 'failed' or fault['dropped'] != 2 or fault['summary']['count'] != 1:
        raise ValueError('真实队列溢出没有留下失败封存')
    captures = sorted((output / 'ack').glob('*.jsonl'))
    if len(captures) != 2:
        raise ValueError('两个真实认证 ACK 测试必须分别产出捕获文件')
    for path in captures:
        envelopes = read_ack_capture(path, os.environ['GITHUB_SHA'], os.environ['GITHUB_RUN_ID'], os.environ['GITHUB_RUN_ATTEMPT'])
        sent = path.with_suffix('.sent.bin')
        if sent.exists():
            record = json.loads(path.read_bytes().splitlines()[1])
            if len(envelopes) != 1 or base64.b64decode(record['raw_body_base64']) != sent.read_bytes():
                raise ValueError('真实 QUIC 发送字节与认证 reader 接收字节不一致')
        elif len(envelopes) != 2:
            raise ValueError('同批准双切缺少两个实际 reader ACK')
        print(f'{path.name}: {len(envelopes)} 个真实认证 ACK')


if __name__ == '__main__':
    main(Path(sys.argv[1]))
