# SPDX-License-Identifier: AGPL-3.0-only
"""生成包含来源实体、补丁、构建脚本、许可证与哈希的源码资产。"""
import argparse
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
from archive_io import inventory, sha256, zip_tree
from fetch_sources import fetch, verify_tree
from provenance import build_info, checksum_directory, collect_licenses, dependency_packages, spdx
from source_lock import DEFAULT_LOCK, REPO, dump, load_lock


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
        info = build_info(lock, 'source-license')
        dump(bundle / 'BUILD-INFO.json', info)
        dump(bundle / 'media-sbom.spdx.json', spdx(lock, info, dependency_packages(dependency_bundle) if dependency_bundle else ()))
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
