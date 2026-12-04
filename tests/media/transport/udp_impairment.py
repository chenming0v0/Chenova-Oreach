# SPDX-License-Identifier: AGPL-3.0-only
"""云端真实UDP转发器：默认1%丢包与1%乱序，不解包QUIC，不生成媒体反馈。"""
from __future__ import annotations
import argparse
import heapq
import itertools
import json
import os
import random
import selectors
import socket
import time
from pathlib import Path


def endpoint(value: str) -> tuple[str, int]:
    host, port = value.rsplit(':', 1)
    return host, int(port)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument('--listen', type=endpoint, required=True)
    parser.add_argument('--target', type=endpoint, required=True)
    parser.add_argument('--loss', type=float, default=0.01)
    parser.add_argument('--reorder', type=float, default=0.01)
    parser.add_argument('--delay-ms', type=float, default=25)
    parser.add_argument('--duration', type=float, default=120)
    parser.add_argument('--seed', type=int, default=57)
    parser.add_argument('--ready', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted':
        raise SystemExit('仅真正GitHub托管runner执行UDP转发')
    if not (0 <= args.loss <= 1 and 0 <= args.reorder <= 1 and args.delay_ms >= 0 and args.duration > 0):
        raise SystemExit('无效丢包/乱序参数')
    rng = random.Random(args.seed)
    selector = selectors.DefaultSelector()
    front = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    front.bind(args.listen)
    front.setblocking(False)
    selector.register(front, selectors.EVENT_READ, None)
    mappings = {}
    pending = []
    sequence = itertools.count()
    counters = {'received': 0, 'forwarded': 0, 'dropped': 0, 'reordered': 0, 'queue_dropped': 0,
                'loss': args.loss, 'reorder': args.reorder, 'seed': args.seed,
                'frame_presented_evidence': False, 'idr_recovery_evidence': False}
    args.ready.write_text(json.dumps({'listen': front.getsockname(), 'target': args.target}))
    deadline = time.monotonic() + args.duration

    def enqueue(outgoing, address, payload):
        counters['received'] += 1
        if rng.random() < args.loss:
            counters['dropped'] += 1
            return
        if len(pending) >= 1024:
            counters['queue_dropped'] += 1
            return
        delay = 0
        if rng.random() < args.reorder:
            delay = args.delay_ms / 1000
            counters['reordered'] += 1
        heapq.heappush(pending, (time.monotonic() + delay, next(sequence), outgoing, address, payload))

    try:
        while time.monotonic() < deadline:
            now = time.monotonic()
            while pending and pending[0][0] <= now:
                _, _, outgoing, address, payload = heapq.heappop(pending)
                try:
                    outgoing.sendto(payload, address)
                    counters['forwarded'] += 1
                except BlockingIOError:
                    counters['queue_dropped'] += 1
            wait = min(0.01, max(0, pending[0][0] - now)) if pending else 0.01
            for key, _ in selector.select(wait):
                data, sender = key.fileobj.recvfrom(65536)
                if key.fileobj is front:
                    if sender not in mappings:
                        if len(mappings) >= 64:
                            counters['queue_dropped'] += 1
                            continue
                        upstream = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
                        upstream.bind(('0.0.0.0', 0))
                        upstream.setblocking(False)
                        mappings[sender] = upstream
                        selector.register(upstream, selectors.EVENT_READ, sender)
                    enqueue(mappings[sender], args.target, data)
                elif sender == args.target:
                    enqueue(front, key.data, data)
    finally:
        for upstream in mappings.values():
            upstream.close()
        front.close()
        selector.close()
        args.output.write_text(json.dumps(counters, indent=2))


if __name__ == '__main__':
    main()
