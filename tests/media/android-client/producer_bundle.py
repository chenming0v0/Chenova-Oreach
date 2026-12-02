# SPDX-License-Identifier: AGPL-3.0-only
"""按 producer run 身份暂存同轮 Windows 媒体验证产物；只处理文件与摘要。"""
import argparse
import json
import os
import shutil
import stat
import zipfile
from pathlib import Path

from archive_io import safe_path, sha256
from source_lock import load_lock


def extract(archive, destination, identity):
    with zipfile.ZipFile(archive) as package:
        seen = set()
        for member in package.infolist():
            name = str(safe_path(member.filename))
            if name.casefold() in seen or stat.S_ISLNK(member.external_attr >> 16):
                raise ValueError('归档路径重复或包含链接: ' + str(archive))
            seen.add(name.casefold())
        destination.mkdir(parents=True, exist_ok=False)
        for member in package.infolist():
            target = destination / str(safe_path(member.filename))
            if member.is_dir():
                target.mkdir(parents=True, exist_ok=True)
            else:
                target.parent.mkdir(parents=True, exist_ok=True)
                with package.open(member) as source, target.open('xb') as out:
                    shutil.copyfileobj(source, out)
    verify(destination, identity)


def verify(root, identity):
    sums = root / 'SHA256SUMS'
    if not sums.is_file():
        raise ValueError('产物缺少SHA256SUMS: ' + str(root))
    expected = {}
    for line in sums.read_text(encoding='utf-8').splitlines():
        digest, name = line.split('  ', 1)
        name = str(safe_path(name))
        if name in expected:
            raise ValueError('校验和路径重复')
        expected[name] = digest
    files = {path.relative_to(root).as_posix() for path in root.rglob('*') if path.is_file() and path.name != 'SHA256SUMS'}
    if files != set(expected):
        raise ValueError('归档实体集合与校验和不符: ' + str(root))
    for name, digest in expected.items():
        if sha256(root / name) != digest:
            raise ValueError('产物hash不匹配: ' + name)
    info = json.loads((root / 'BUILD-INFO.json').read_text(encoding='utf-8'))
    for key, value in [('source_sha', identity['source_sha']), ('run_id', identity['run_id']),
                       ('run_attempt', identity['run_attempt']),
                       ('lock_sha256', load_lock()['_sha256'])]:
        if str(info.get(key)) != str(value):
            raise ValueError('产物不属于本次producer: ' + key)
    if info.get('status') != 'built':
        raise ValueError('producer产物尚未完成构建')
    return info


def stage(incoming, output, identity):
    incoming, output = Path(incoming), Path(output)
    if output.exists():
        raise ValueError('暂存目录必须不存在: ' + str(output))
    output.mkdir(parents=True)
    extract(incoming / 'clients' / 'media-release-clients-complete.zip', output / 'clients', identity)
    extract(incoming / 'sunshine' / 'media-release-windows-complete.zip', output / 'host-bundle', identity)
    extract(output / 'host-bundle' / 'sunshine-windows-x64-portable.zip',
            output / 'install' / 'resources' / 'media' / 'sunshine', identity)
    tools = output / 'tools'
    tools.mkdir()
    staged = {}
    for name in ('windows-host-harness.exe', 'oreach-host-os-window.exe'):
        source = incoming / 'tools' / name
        if not source.is_file() or source.stat().st_size == 0:
            raise ValueError('缺少同轮host工具: ' + name)
        shutil.copy2(source, tools / name)
        staged[name] = sha256(source)
    for required in ('clients/native/oreach_media_client.dll', 'clients/native/input_roundtrip.exe',
                     'install/resources/media/sunshine/sunshine.exe'):
        if not (output / required).is_file():
            raise ValueError('暂存产物缺少: ' + required)
    record = {'schema_version': 1, 'producer': identity, 'tools': staged,
              'clients': sha256(output / 'clients/native/oreach_media_client.dll'),
              'sunshine': sha256(output / 'install/resources/media/sunshine/sunshine.exe')}
    (output / 'stage.json').write_text(json.dumps(record, ensure_ascii=False, indent=2) + '\n',
                                       encoding='utf-8', newline='\n')
    return record


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=('stage',))
    parser.add_argument('--incoming', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    parser.add_argument('--producer-sha', required=True)
    parser.add_argument('--producer-run', required=True)
    parser.add_argument('--producer-attempt', required=True)
    args = parser.parse_args()
    if len(args.producer_sha) != 40 or any(ch not in '0123456789abcdef' for ch in args.producer_sha):
        parser.error('producer SHA 无效')
    if not os.environ.get('GITHUB_ACTIONS') == 'true':
        parser.error('只允许在真正云端执行')
    stage(args.incoming, args.output, {
        'source_sha': args.producer_sha,
        'run_id': str(args.producer_run),
        'run_attempt': str(args.producer_attempt),
    })


if __name__ == '__main__':
    main()
