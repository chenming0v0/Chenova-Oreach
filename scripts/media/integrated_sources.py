# SPDX-License-Identifier: AGPL-3.0-only
"""把任务51/52的固定接缝应用到独立来源树，并验证真实文件与补丁账本。"""
import json
from pathlib import Path
import subprocess
import sys
from source_lock import REPO

HOST = REPO / 'engine/host/windows/upstream'


def verify_host(source, state='after'):
    subprocess.run([sys.executable, '-B', str(HOST / 'apply_patch.py'), '--source', str(source), '--check'], check=True)


def apply_host(source):
    subprocess.run([sys.executable, '-B', str(HOST / 'apply_patch.py'), '--source', str(source)], check=True)


def prepare_protocol(lock, sources, output):
    subprocess.run([sys.executable, '-B', str(REPO / 'tests/media/protocol/prepare_sources.py'),
                    '--sources', str(sources), '--output', str(output),
                    '--json-source', str(sources / 'nlohmann-json')], check=True)
    actual = json.loads((output / 'oreach-protocol-patches.json').read_text(encoding='utf-8'))['patches']
    expected = [Path(x['path']).name for x in lock['integration_files']
                if x['path'].startswith('third_party/media/patches/moonlight/') and x['path'].endswith('.patch')]
    if [x['path'] for x in actual] != expected:
        raise ValueError('公共客户端 prepare_sources 的补丁顺序/hash 与锁不符')
