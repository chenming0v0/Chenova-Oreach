# SPDX-License-Identifier: AGPL-3.0-only
"""云端测试工具使用固定wheel，同时保留完整源码与许可证。"""
import json
import os
from pathlib import Path
import subprocess
import sys
from archive_io import download, extract_tar
from provenance import build_info, checksum_directory
from source_lock import dump, load_lock


def prepare(output):
    if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('COMPUTERNAME', '').lower() == 'hei1491':
        raise RuntimeError('测试工具仅允许在GitHub云端安装')
    lock = json.loads(Path(__file__).with_name('cloud-tools.lock.json').read_text(encoding='utf-8'))
    output.mkdir(parents=True, exist_ok=False)
    wheel = None
    for record in lock['files']:
        target = output / record['filename']
        download(record['url'], target, record['sha256'])
        if target.suffix == '.whl':
            wheel = target
        else:
            extract_tar(target, output / 'source')
    if not wheel or not (output / 'source/LICENSE').is_file():
        raise ValueError('测试工具wheel、源码或许可证不完整')
    dump(output / 'cloud-tools.lock.json', lock)
    subprocess.run([sys.executable, '-m', 'pip', 'install', '--no-index', '--no-deps', str(wheel)], check=True)
    dump(output / 'BUILD-INFO.json', build_info(load_lock(), 'cloud-test-tools'))
    checksum_directory(output)
