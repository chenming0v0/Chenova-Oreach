# SPDX-License-Identifier: AGPL-3.0-only
"""解开同次 CI 的原生包，暂存实际受控 host 布局。"""
import argparse
import json
from pathlib import Path
import shutil
import stat
import zipfile
from archive_io import safe_path


def extract(archive, destination):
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
    verify(destination)


def verify(root):
    info = json.loads((root / 'BUILD-INFO.json').read_text(encoding='utf-8'))
    if info.get('status') != 'built':
        raise ValueError('产物尚未完成构建')


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--incoming', type=Path, required=True)
    p.add_argument('--output', type=Path, required=True)
    a = p.parse_args()
    if a.output.exists():
        p.error('交互输入目录必须不存在')
    extract(a.incoming / 'clients/media-release-clients-complete.zip', a.output / 'clients')
    extract(a.incoming / 'sunshine/media-release-windows-complete.zip', a.output / 'host-bundle')
    extract(a.output / 'host-bundle/sunshine-windows-x64-portable.zip', a.output / 'install/resources/media/sunshine')
