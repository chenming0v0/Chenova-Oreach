# SPDX-License-Identifier: AGPL-3.0-only
"""随包收集原生构建及本次 Rust/Go 构建的对应源码和许可。"""
import argparse
import json
from pathlib import Path
import shutil
import subprocess
import zipfile
from common import REPO, copy_unique, dump, read, require_cloud


def copy_media_materials(bundle, name, destination):
    source = bundle / 'corresponding-source'
    target = destination / name
    target.mkdir(parents=True, exist_ok=False)
    copy_unique(source / 'media-sources.zip', target / 'media-sources.zip')
    copy_unique(source / 'media-sbom.spdx.json', target / 'media-sbom.spdx.json')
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
    (output / 'licenses/rust').mkdir(parents=True, exist_ok=True)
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
                    print('::warning::Cargo 依赖缺少许可证文件和声明：' + key)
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
                print('::warning::Go 依赖缺少许可证文件：' + module['Path'])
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
