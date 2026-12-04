# SPDX-License-Identifier: AGPL-3.0-only
"""生成包含来源实体、补丁、构建脚本、许可证与哈希的源码资产。"""
import argparse
import json
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
from archive_io import inventory, safe_path, sha256, zip_tree
from fetch_sources import fetch, verify_tree
from provenance import build_info, checksum_directory, collect_licenses, dependency_packages, spdx
from source_lock import DEFAULT_LOCK, GPL_PATCH_BINDINGS, REPO, dump, load_lock
from vendor_sources import assemble_vendor_sources


def _records_by_id(records, description):
    if not isinstance(records, list):
        raise ValueError(f'源码归档 {description} 不是列表')
    result = {}
    for record in records:
        identifier = record.get('id') if isinstance(record, dict) else None
        if not isinstance(identifier, str) or not identifier or identifier in result:
            raise ValueError(f'源码归档 {description} package ID 缺失或重复：{identifier}')
        result[identifier] = record
    return result


def _files_by_path(files, description):
    if not isinstance(files, list):
        raise ValueError(f'源码归档 {description} 许可文件不是列表')
    result = {}
    for item in files:
        try:
            raw_path = item['path']
            relative = str(safe_path(raw_path))
        except (KeyError, TypeError) as error:
            raise ValueError(f'源码归档 {description} 许可文件路径无效') from error
        if raw_path != relative:
            raise ValueError(f'源码归档 {description} 许可文件路径非规范：{raw_path}')
        if relative in result:
            raise ValueError(f'源码归档 {description} 许可文件路径重复：{relative}')
        result[relative] = item
    return result


def verify_patch_license_archive(bundle, lock):
    bundle = Path(bundle)
    for relative in ('upstreams.lock.json', 'oreach/third_party/media/upstreams.lock.json'):
        path = bundle / safe_path(relative)
        if not path.is_file() or sha256(path) != lock['_sha256']:
            raise ValueError(f'源码归档缺少一致的来源锁：{relative}')
    license_index_path = bundle / 'licenses/index.json'
    license_index = json.loads(license_index_path.read_text(encoding='utf-8'))
    catalog_path = bundle / 'oreach/licenses/media/catalog.json'
    catalog = json.loads(catalog_path.read_text(encoding='utf-8'))
    license_entities = _records_by_id(license_index, 'licenses/index.json')
    catalog_packages = _records_by_id(catalog.get('packages'), 'media catalog')
    packages = {package['id']: package for package in lock['packages']}
    if len(packages) != len(lock['packages']):
        raise ValueError('source lock package ID 重复')
    if catalog.get('lock_sha256') != lock['_sha256']:
        raise ValueError('源码归档 catalog 未绑定当前来源锁')
    if set(catalog_packages) != set(packages) or set(license_entities) != set(packages):
        raise ValueError('源码归档 catalog/index package 集合与来源锁不一致')

    catalog_upstream = bundle / 'oreach/licenses/media/upstream'
    for package_id, package in packages.items():
        catalog_package = catalog_packages[package_id]
        index_entity = license_entities[package_id]
        for label, record in (('catalog', catalog_package), ('index', index_entity)):
            if (record.get('license') != package['license']
                    or record.get('revision') != package['revision']):
                raise ValueError(f'源码归档 {label} package 元数据与来源锁不一致：{package_id}')

        source_prefix = safe_path(package['source_subdir'])
        package_prefix = safe_path(package_id)
        expected_catalog_paths = [str(source_prefix / safe_path(relative))
                                  for relative in package['license_files']]
        expected_index_paths = [str(package_prefix / safe_path(relative))
                                for relative in package['license_files']]
        if (len(expected_catalog_paths) != len(set(expected_catalog_paths))
                or len(expected_index_paths) != len(set(expected_index_paths))):
            raise ValueError(f'source lock 许可文件路径重复：{package_id}')
        catalog_files = _files_by_path(catalog_package.get('files'), f'catalog/{package_id}')
        index_files = _files_by_path(index_entity.get('files'), f'index/{package_id}')
        if (set(catalog_files) != set(expected_catalog_paths)
                or set(index_files) != set(expected_index_paths)):
            raise ValueError(f'源码归档 catalog/index 许可路径集合与来源锁不一致：{package_id}')

        for relative, catalog_relative, index_relative in zip(
                package['license_files'], expected_catalog_paths, expected_index_paths):
            catalog_file = catalog_files[catalog_relative]
            index_file = index_files[index_relative]
            if catalog_file.get('sha256') != index_file.get('sha256'):
                raise ValueError(f'源码归档 catalog/index 许可 SHA-256 不一致：{catalog_relative}')
            catalog_material = catalog_upstream / safe_path(catalog_relative)
            index_material = bundle / 'licenses' / safe_path(index_relative)
            source_material = bundle / 'upstream' / safe_path(catalog_relative)
            if not source_material.is_file():
                raise ValueError(f'源码归档缺少来源锁路径下的原始许可文件：{catalog_relative}')
            source_sha = sha256(source_material)
            if index_file.get('sha256') != source_sha:
                raise ValueError(f'源码归档 index 许可 SHA-256 与已验证来源不一致：{index_relative}')
            if (not catalog_material.is_file()
                    or sha256(catalog_material) != source_sha):
                raise ValueError(f'源码归档 catalog 许可字节与来源 SHA-256 不一致：{catalog_relative}')
            if (not index_material.is_file()
                    or sha256(index_material) != source_sha):
                raise ValueError(f'源码归档 index 许可字节与来源 SHA-256 不一致：{index_relative}')

    integration = {record['path']: record for record in lock.get('integration_files', [])}
    for relative, binding in GPL_PATCH_BINDINGS.items():
        record = integration.get(relative)
        if record is None or record.get('license') != 'GPL-3.0-only':
            raise ValueError(f'源码归档缺少 GPL 补丁许可绑定：{relative}')
        patch = bundle / 'oreach' / safe_path(relative)
        if not patch.is_file() or sha256(patch) != record['sha256']:
            raise ValueError(f'源码归档补丁与锁定摘要不一致：{relative}')
        header = patch.read_bytes().splitlines()[0].decode('utf-8')
        if header != f'# SPDX-License-Identifier: {record["license"]}':
            raise ValueError(f'源码归档补丁缺少匹配的 SPDX：{relative}')
        component = packages[binding['component']]
        entity = license_entities.get(component['id'])
        if (entity is None or entity.get('license') != component['license']
                or entity.get('revision') != component['revision']):
            raise ValueError(f'源码归档缺少匹配的 GPL 来源实体：{component["id"]}')
        files = {item['path']: item for item in entity.get('files', [])}
        primary_license = None
        for index, source_path in enumerate(component['license_files']):
            relative_license = f'{component["id"]}/{safe_path(source_path).as_posix()}'
            entry = files.get(relative_license)
            path = bundle / 'licenses' / safe_path(relative_license)
            if entry is None or not path.is_file() or sha256(path) != entry['sha256']:
                raise ValueError(f'源码归档缺少哈希匹配的 GPL 正文：{relative_license}')
            if index == 0:
                primary_license = path.read_text(encoding='utf-8', errors='replace').casefold()
        if (primary_license is None or 'gnu general public license' not in primary_license
                or 'version 3' not in primary_license):
            raise ValueError(f'源码归档没有组件对应的 GPLv3 正文：{component["id"]}')


def package(lock_path, sources, output, cache=None, zstd=False, dependency_bundle=None):
    lock = load_lock(lock_path)
    if output.exists():
        raise ValueError('产物目录必须不存在，避免混入旧结果')
    fetch(lock_path, sources, cache)
    verify_tree(lock, sources)
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='.package-', dir=output.parent) as tmp:
        bundle = Path(tmp) / 'media-sources'
        shutil.copytree(sources / 'sources', bundle / 'upstream')
        if (sources / 'prepared').is_dir():
            shutil.copytree(sources / 'prepared', bundle / 'prepared')
        shutil.copy2(sources / 'source-ledger.json', bundle / 'source-ledger.json')
        shutil.copy2(lock_path, bundle / 'upstreams.lock.json')
        (bundle / 'oreach/third_party/media').mkdir(parents=True)
        shutil.copy2(lock_path, bundle / 'oreach/third_party/media/upstreams.lock.json')
        for rel in ['scripts/media', 'licenses/media', 'third_party/media/README.md', 'NOTICE.media.md',
                    '.github/workflows/media-source-control2.yml', 'tests/media/build', 'LICENSE']:
            src, dest = REPO / rel, bundle / 'oreach' / rel
            dest.parent.mkdir(parents=True, exist_ok=True)
            if src.is_dir():
                shutil.copytree(src, dest, ignore=shutil.ignore_patterns('__pycache__', '*.pyc'))
            else:
                shutil.copy2(src, dest)
        # 对应源码包含编译所需公共头、局部测试和根构建文件，隐藏文件一同保留。
        for rel in ['engine', 'desktopApp/src', 'androidApp/src', 'app/src', 'contracts',
                    'tests/media/protocol', 'tests/media/windows-client', 'tests/media/windows-host',
                    'tests/media/android-client', 'tests/media/android-host',
                    'third_party/media/patches', 'gradle', 'gradlew', 'gradlew.bat',
                    'settings.gradle.kts', 'build.gradle.kts', 'gradle.properties',
                    'desktopApp/build.gradle.kts', 'androidApp/build.gradle.kts', 'app/build.gradle.kts',
                    'rust-toolchain.toml', 'CMakeLists.txt', 'cmake', '.github/workflows/media-control2.yml']:
            src, dest = REPO / rel, bundle / 'oreach' / rel
            if src.is_dir():
                shutil.copytree(src, dest, dirs_exist_ok=True,
                                ignore=shutil.ignore_patterns('target', 'build', '.git', '__pycache__', '*.pyc', 'local.properties'))
            elif src.is_file():
                dest.parent.mkdir(parents=True, exist_ok=True); shutil.copy2(src, dest)
        for p in lock['packages']:
            for patch in p['patch_series']:
                src = REPO / patch['path']
                if sha256(src) != patch['sha256']:
                    raise ValueError('打包时补丁发生变化')
                dest = bundle / 'oreach' / patch['path']; dest.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(src, dest)
        if dependency_bundle:
            shutil.copytree(dependency_bundle, bundle / 'windows-dependencies')
            import json
            npm_manifest = bundle / 'windows-dependencies/npm/expanded-lock.json'
            npm = json.loads(npm_manifest.read_text(encoding='utf-8')) if npm_manifest.exists() else {'packages': []}
            for record in npm['packages']:
                if not record.get('redistribute', True):
                    (bundle / 'windows-dependencies/npm' / record['archive']).unlink()
                    record['archive_status'] = 'build-tool-only-not-redistributed'
            if npm_manifest.exists():
                dump(npm_manifest, npm)
        collect_licenses(lock, sources / 'sources', bundle / 'licenses')
        verify_patch_license_archive(bundle, lock)
        vendor_packages = assemble_vendor_sources(bundle)
        info = build_info(lock, 'source-license')
        dump(bundle / 'BUILD-INFO.json', info)
        extra_packages = dependency_packages(dependency_bundle) if dependency_bundle else []
        dump(bundle / 'media-sbom.spdx.json', spdx(lock, info, extra_packages + vendor_packages))
        dump(bundle / 'file-manifest.json', inventory(bundle))
        output.mkdir()
        shutil.copy2(bundle / 'BUILD-INFO.json', output / 'BUILD-INFO.json')
        shutil.copy2(bundle / 'media-sbom.spdx.json', output / 'media-sbom.spdx.json')
        if zstd:
            raw = Path(tmp) / 'media-sources.tar'
            with tarfile.open(raw, 'w', format=tarfile.PAX_FORMAT) as tar:
                tar.add(bundle, arcname='media-sources', recursive=True)
            subprocess.run(['zstd', '-T0', '-8', str(raw), '-o', str(output / 'media-sources.tar.zst')], check=True)
        else:
            zip_tree(bundle, output / 'media-sources.zip')
        checksum_directory(output)
    return info


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--lock', type=Path, default=DEFAULT_LOCK)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--sources', type=Path, default=REPO / 'build/media-sources')
    parser.add_argument('--cache', type=Path)
    parser.add_argument('--zstd', action='store_true')
    parser.add_argument('--dependency-bundle', type=Path)
    args = parser.parse_args()
    package(args.lock, args.sources, args.output, args.cache, args.zstd, args.dependency_bundle)


if __name__ == '__main__':
    main()
