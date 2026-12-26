# SPDX-License-Identifier: AGPL-3.0-only
"""给任务73云端测试准备共享锁中的原始源码，避免混入平台补丁。"""
import argparse
import os
from pathlib import Path
import subprocess
import sys
import urllib.request
from archive_io import HTTPSRedirect, extract_tar, https_url
from provenance import build_info
from source_lock import REPO, dump, load_lock


def fetch_archive(url, archive, expected_bytes):
    https_url(url)
    if archive.is_file() and archive.stat().st_size == expected_bytes:
        return
    archive.parent.mkdir(parents=True, exist_ok=True)
    opener = urllib.request.build_opener(HTTPSRedirect())
    with opener.open(url, timeout=180) as response:
        content = response.read(expected_bytes + 1)
    if len(content) != expected_bytes:
        raise ValueError(f'MTU 原始归档大小变化：{archive.name}')
    archive.write_bytes(content)


def prepare_sources(lock, output, cache):
    if output.exists():
        raise ValueError('MTU原始来源目录必须不存在')
    # 源码证据在测试目录维护；这里严格与共享来源锁交叉核对。
    import json
    reference = json.loads((REPO / 'tests/media/protocol/mtu/upstream-evidence.json').read_text())
    packages = {p['id']: p for p in lock['packages']}
    for expected in reference['packages']:
        package = packages[expected['id']]
        for field in ('revision', 'archive_url'):
            if package[field] != expected[field]:
                raise ValueError(f'MTU测试来源与共享锁不一致：{package["id"]}/{field}')
        archive = cache / (package['id'] + '.tar.gz')
        fetch_archive(package['archive_url'], archive, expected['archive_bytes'])
        extract_tar(archive, output / package['id'])
    dump(output / 'source-ledger.json', {'packages': reference['packages'],
                                         'files': {p.relative_to(output).as_posix(): p.stat().st_size
                                                   for p in sorted(output.rglob('*')) if p.is_file()}})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--work', type=Path, required=True)
    parser.add_argument('--cache', type=Path, required=True)
    args = parser.parse_args()
    if (os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted'
            or os.environ.get('COMPUTERNAME', '').lower() == 'hei1491'):
        parser.error('仅真正GitHub托管runner允许执行MTU构建及网络测试')
    lock = load_lock()
    args.work.mkdir(parents=True, exist_ok=False)
    info = build_info(lock, 'protocol-mtu')
    info['status'] = 'failed'
    try:
        sources = args.work / 'sources'
        prepare_sources(lock, sources, args.cache)
        subprocess.run([sys.executable, '-B', REPO / 'tests/media/protocol/mtu/run_cloud.py',
                        '--sources', sources, '--work', args.work / 'evidence'], check=True)
        info['status'] = 'passed'
    finally:
        dump(args.work / 'BUILD-INFO.json', info)


if __name__ == '__main__':
    main()
