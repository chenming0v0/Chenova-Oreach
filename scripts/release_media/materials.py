# SPDX-License-Identifier: AGPL-3.0-only
"""核对producer对应源码实体，并收集本次Rust/Go构建的完整源码。"""
import argparse
import json
from pathlib import Path
import shutil
import subprocess
import zipfile
from common import REPO, copy_unique, dump, file_map, match_identity, nonempty, preview, read, require_cloud, sha256, verify_tree


def verify_sources(folder, expected, allow_bootstrap=False):
    verify_tree(folder, legacy=True)
    match_identity(read(folder / 'BUILD-INFO.json'), expected)
    source = nonempty(folder / 'media-sources.zip')
    lock = read(REPO / 'third_party/media/upstreams.lock.json')
    with zipfile.ZipFile(source) as archive:
        from common import safe_path
        for member in archive.infolist():
            safe_path(member.orig_filename)
            if member.orig_filename != member.filename:
                raise ValueError('对应源码路径被平台改写')
        names = archive.namelist()
        if len(names) != len(set(names)):
            raise ValueError('对应源码归档有重复条目')
        ledger = json.loads(archive.read('file-manifest.json'))
        actual = {n for n in names if not n.endswith('/') and n != 'file-manifest.json'}
        if actual != {item['path'] for item in ledger}:
            raise ValueError('对应源码实体集合不完整')
        from common import safe_path
        import hashlib
        for item in ledger:
            safe_path(item['path'])
            with archive.open(item['path']) as stream:
                digest = hashlib.file_digest(stream, 'sha256').hexdigest()
            if digest != item['sha256'] or archive.getinfo(item['path']).file_size != item['size']:
                raise ValueError('对应源码hash或大小不符：' + item['path'])
        match_identity(json.loads(archive.read('BUILD-INFO.json')), expected)
        if hashlib.sha256(archive.read('upstreams.lock.json')).hexdigest() != expected['lock_sha256']:
            raise ValueError('对应源码锁不符')
        for package in lock['packages']:
            prefix = 'upstream/' + package['source_subdir'].removeprefix('sources/') + '/'
            if not any(n.startswith(prefix) for n in names):
                raise ValueError('缺少固定上游源码：' + package['id'])
            for license_file in package['license_files']:
                if not archive.read('licenses/' + package['id'] + '/' + license_file):
                    raise ValueError('缺少上游许可证：' + package['id'])
        expanded_name = 'windows-dependencies/msys2/expanded-lock.json'
        if expanded_name in names:
            expanded = json.loads(archive.read(expanded_name))
            allowed = ('locked', 'bootstrap-review-required') if allow_bootstrap else ('locked',)
            if ((expanded.get('mode') not in allowed and not preview())
                    or expanded.get('upstream_lock_sha256') != expected['lock_sha256']):
                raise ValueError('对应源码中MSYS2锁未审核或来源锁不一致')
            for package in expanded['packages']:
                for kind in ('binary', 'source'):
                    entity = package[kind]
                    for suffix, key in (('', 'sha256'), ('.sig', 'signature_sha256')):
                        name = f'windows-dependencies/msys2/{kind}/{entity["filename"]}{suffix}'
                        with archive.open(name) as stream:
                            if hashlib.file_digest(stream, 'sha256').hexdigest() != entity[key]:
                                raise ValueError('MSYS2源码/二进制/签名实体不符：' + name)
                for license_file in package['license_files']:
                    name = 'windows-dependencies/msys2/' + license_file['path']
                    if hashlib.sha256(archive.read(name)).hexdigest() != license_file['sha256']:
                        raise ValueError('MSYS2许可实体不符：' + name)
    return source


def copy_media_materials(bundle, name, expected, destination, allow_bootstrap=False):
    source = verify_sources(bundle / 'corresponding-source', expected, allow_bootstrap)
    if name in ('clients', 'sunshine'):
        with zipfile.ZipFile(source) as archive:
            locked = json.loads(archive.read('windows-dependencies/msys2/expanded-lock.json'))
        if locked != read(bundle / 'windows-expanded-lock.json'):
            raise ValueError('运行库与对应源码的MSYS2 expanded lock不一致')
    target = destination / name
    target.mkdir(parents=True, exist_ok=False)
    copy_unique(source, target / 'media-sources.zip')
    copy_unique(bundle / 'corresponding-source/media-sbom.spdx.json', target / 'media-sbom.spdx.json')
    copy_unique(bundle / 'BUILD-INFO.json', target / 'BUILD-INFO.json')
    for relative in ('windows-expanded-lock.json', 'NOTICE.media.md'):
        if (bundle / relative).exists():
            copy_unique(bundle / relative, target / relative)
    if (bundle / 'licenses').exists():
        shutil.copytree(bundle / 'licenses', target / 'licenses')
    return target


def source_files(source, local=False):
    for path in sorted(source.rglob('*')):
        rel = path.relative_to(source)
        excluded = {'.git', '__pycache__'} | ({'target', 'build', 'dist'} if local else set())
        if path.is_file() and not any(x in excluded for x in rel.parts):
            yield path, rel


def collect_rust(metadata, output):
    packages = read(metadata)['packages']
    output.mkdir(parents=True, exist_ok=True)
    inventory = []
    with zipfile.ZipFile(output / 'rust-sources.zip', 'x', zipfile.ZIP_DEFLATED, strict_timestamps=False) as archive:
        for index, package in enumerate(packages):
            source = Path(package['manifest_path']).parent
            # Git依赖可能从workspace继承许可和构建文件，保存对应checkout源码根。
            if (package.get('source') or '').startswith('git+'):
                for parent in (source, *source.parents):
                    if (parent / '.git').exists():
                        source = parent
                        break
            key = f'{index:04d}-{package["name"]}-{package["version"]}'
            files = list(source_files(source, local=source.is_relative_to(REPO)))
            if not files:
                raise ValueError('Cargo源码实体为空：' + key)
            licenses = []
            for path, relative in files:
                archive.write(path, f'{key}/{relative.as_posix()}')
                if (path.name.lower().startswith(('license', 'licence', 'copying', 'notice', 'copyright'))
                        or relative.as_posix() == package.get('license_file')):
                    copy_unique(path, output / 'licenses/rust' / key / relative)
                    licenses.append(relative.as_posix())
            if not licenses:
                if source.is_relative_to(REPO) and package.get('source') is None:
                    copy_unique(REPO / 'LICENSE', output / 'licenses/rust' / key / 'LICENSE')
                    archive.write(REPO / 'LICENSE', key + '/LICENSE')
                    licenses.append('LICENSE')
                elif package.get('license'):
                    # 上游发布包未附带许可证文件时，按其Cargo.toml声明生成许可声明。
                    notice = (f'{package["name"]} {package["version"]}\n'
                              f'Declared license (Cargo.toml): {package["license"]}\n'
                              f'Source: {package.get("repository") or package["source"]}\n')
                    target = output / 'licenses/rust' / key / 'DECLARED-LICENSE.txt'
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_text(notice, encoding='utf-8', newline='\n')
                    archive.writestr(key + '/DECLARED-LICENSE.txt', notice)
                    licenses.append('DECLARED-LICENSE.txt')
                else:
                    raise ValueError('Cargo依赖缺少许可证实体：' + key)
            inventory.append(dict(name=package['name'], version=package['version'], source=package['source'],
                                  license=package['license'], directory=key, license_files=licenses))
        archive.write(REPO / 'engine/Cargo.lock', 'Cargo.lock')
    dump(output / 'rust-dependencies.json', inventory)


def json_stream(raw):
    decoder, offset = json.JSONDecoder(), 0
    while offset < len(raw):
        while offset < len(raw) and raw[offset].isspace():
            offset += 1
        if offset == len(raw):
            break
        item, offset = decoder.raw_decode(raw, offset)
        yield item


def collect_go(output, env=None):
    require_cloud()
    root = REPO / 'engine/native/tsnet'
    subprocess.run(['go', 'mod', 'verify'], cwd=root, env=env, check=True)
    # 只归档该目标实际链接到的模块，每个模块仍保存完整源码；不下载其他平台的固件/开发工具。
    packages = json_stream(subprocess.check_output(['go', 'list', '-mod=readonly', '-deps', '-json', '.'],
                                                  cwd=root, env=env, text=True))
    used = sorted({package['Module']['Path'] for package in packages if package.get('Module')})
    if not used:
        raise ValueError('Go实际模块依赖为空')
    modules = list(json_stream(subprocess.check_output(['go', 'list', '-mod=readonly', '-m', '-json', *used],
                                                       cwd=root, env=env, text=True)))
    output.mkdir(parents=True, exist_ok=True)
    inventory = []
    with zipfile.ZipFile(output / 'go-sources.zip', 'x', zipfile.ZIP_DEFLATED, strict_timestamps=False) as archive:
        for index, module in enumerate(modules):
            if module.get('Replace') or not module.get('Dir'):
                raise ValueError('Go依赖缺实体或出现未锁定替换：' + module['Path'])
            source = Path(module['Dir'])
            key = f'{index:04d}'
            licenses = []
            for path, relative in source_files(source, local=bool(module.get('Main'))):
                archive.write(path, f'modules/{key}/{relative.as_posix()}')
                if path.name.lower().startswith(('license', 'licence', 'copying', 'notice', 'patents', 'copyright')):
                    copy_unique(path, output / 'licenses/go' / key / relative)
                    licenses.append(relative.as_posix())
            if module.get('Main'):
                copy_unique(REPO / 'LICENSE', output / 'licenses/go' / key / 'LICENSE')
                archive.write(REPO / 'LICENSE', f'modules/{key}/LICENSE')
                licenses.append('LICENSE')
            if not licenses:
                raise ValueError('Go依赖无许可证实体：' + module['Path'])
            inventory.append({**{k: module[k] for k in ('Path', 'Version', 'Sum', 'GoModSum') if k in module},
                              'directory': key, 'license_files': licenses})
        # Go运行时和标准库也进入可重建来源。
        goroot = Path(subprocess.check_output(['go', 'env', 'GOROOT'], env=env, text=True).strip())
        for name in ('src', 'LICENSE', 'PATENTS', 'VERSION', 'go.env'):
            path = goroot / name
            if path.is_dir():
                for item, relative in source_files(path):
                    archive.write(item, f'go-toolchain/{name}/{relative.as_posix()}')
            elif path.is_file():
                archive.write(path, 'go-toolchain/' + name)
        copy_unique(goroot / 'LICENSE', output / 'licenses/go-runtime/LICENSE')
    dump(output / 'go-modules.json', inventory)
    for name in ('go.mod', 'go.sum', 'NOTICE.md'):
        copy_unique(root / name, output / name)


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--go', action='store_true')
    p.add_argument('--metadata', type=Path)
    p.add_argument('--output', type=Path, required=True)
    a = p.parse_args()
    if a.go:
        collect_go(a.output)
    else:
        collect_rust(a.metadata, a.output)
