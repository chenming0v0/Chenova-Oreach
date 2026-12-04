# SPDX-License-Identifier: AGPL-3.0-only
"""校验同次CI完整包与SHA256SUMS，暂存实际受控host布局。"""
import argparse
import json
import os
from pathlib import Path
import shutil
import stat
import zipfile
from archive_io import safe_path, sha256
from source_lock import load_lock


def extract(archive, destination, *, stage=None):
    with zipfile.ZipFile(archive) as z:
        seen = set()
        for member in z.infolist():
            name = str(safe_path(member.filename))
            if name.casefold() in seen or stat.S_ISLNK(member.external_attr >> 16):
                raise ValueError('归档路径重复或包含链接')
            seen.add(name.casefold())
        destination.mkdir(parents=True, exist_ok=False)
        for member in z.infolist():
            target = destination / str(safe_path(member.filename))
            if member.is_dir():
                target.mkdir(parents=True, exist_ok=True)
            else:
                target.parent.mkdir(parents=True, exist_ok=True)
                with z.open(member) as source, target.open('xb') as out:
                    shutil.copyfileobj(source, out)
    if stage is None:
        verify(destination)
    else:
        info = json.loads((destination / 'BUILD-INFO.json').read_text(encoding='utf-8'))
        if info.get('stage') != stage or info.get('status') != 'built':
            raise ValueError('交互包组件或构建状态不符：' + stage)


def verify(root):
    sums = root / 'SHA256SUMS'
    expected = {}
    for line in sums.read_text(encoding='utf-8').splitlines():
        digest, name = line.split('  ', 1)
        name = str(safe_path(name))
        if name in expected:
            raise ValueError('校验和路径重复')
        expected[name] = digest
    files = {p.relative_to(root).as_posix() for p in root.rglob('*') if p.is_file() and p.name != 'SHA256SUMS'}
    if files != set(expected):
        raise ValueError('归档实体集合与校验和不符')
    for name, digest in expected.items():
        if sha256(root / name) != digest:
            raise ValueError('产物hash不匹配：' + name)
    info = json.loads((root / 'BUILD-INFO.json').read_text(encoding='utf-8'))
    for key, value in [('source_sha', os.environ['GITHUB_SHA']), ('run_id', os.environ['GITHUB_RUN_ID']),
                       ('run_attempt', os.environ['GITHUB_RUN_ATTEMPT']), ('lock_sha256', load_lock()['_sha256'])]:
        if str(info[key]) != value:
            raise ValueError('产物来自不同源码、锁或run：' + key)
    if info.get('status') != 'built':
        raise ValueError('产物尚未完成构建')


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--incoming', type=Path, required=True)
    p.add_argument('--output', type=Path, required=True)
    a = p.parse_args()
    if a.output.exists():
        p.error('交互输入目录必须不存在')
    extract(a.incoming / 'clients/media-release-clients-complete.zip', a.output / 'clients', stage='windows-native-clients')
    extract(a.incoming / 'sunshine/media-release-windows-complete.zip', a.output / 'host-bundle', stage='windows-sunshine')
    extract(a.output / 'host-bundle/sunshine-windows-x64-portable.zip', a.output / 'install/resources/media/sunshine', stage='windows-sunshine')
