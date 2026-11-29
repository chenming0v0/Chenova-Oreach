# SPDX-License-Identifier: AGPL-3.0-only
"""为Android owner交付固定NDK依赖和公共协议DSO，不修改平台实现。"""
import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
from archive_io import zip_tree
from fetch_sources import fetch
from native_dependencies import Dependencies, require_cloud
from package_sources import package
from provenance import build_info, checksum_directory, collect_licenses
from source_lock import DEFAULT_LOCK, REPO, dump, load_lock
from windows_sunshine import execute


def audit_elf(binary, readelf, output):
    segments = subprocess.check_output([str(readelf), '-lW', str(binary)], text=True)
    dynamic = subprocess.check_output([str(readelf), '-dW', str(binary)], text=True)
    (output / 'elf-segments.txt').write_text(segments, encoding='utf-8')
    (output / 'elf-dynamic.txt').write_text(dynamic, encoding='utf-8')
    loads = [line.split()[-1] for line in segments.splitlines() if line.strip().startswith('LOAD ')]
    if not loads or any(int(value, 16) < 16384 for value in loads):
        raise ValueError('公共协议DSO未满足16KiB段对齐')
    needed = re.findall(r'\(NEEDED\).*?\[(.*?)\]', dynamic)
    allowed = {'libc.so', 'libm.so', 'libdl.so', 'liblog.so', 'libandroid.so'}
    if set(needed) - allowed:
        raise ValueError('NDK依赖未随包或出现第二份C++运行库：' + str(set(needed) - allowed))
    dump(output / 'elf-audit.json', {'loads': loads, 'needed': needed, 'status': 'passed'})


def build(abi, ndk, work, output, lock_path=DEFAULT_LOCK):
    require_cloud()
    if work.exists() or output.exists():
        raise ValueError('NDK工作/产物目录必须不存在')
    logs = work / 'logs'; logs.mkdir(parents=True)
    lock = load_lock(lock_path)
    sources = work / 'source-snapshot'; fetch(lock_path, sources)
    prefix = work / 'prefix'
    deps = Dependencies(sources, work / 'dependency-build', prefix, lock_path, abi, ndk)
    deps.build()
    builddir = work / 'protocol'
    args = ['cmake', '-S', REPO / 'scripts/media/android', '-B', builddir, '-G', 'Ninja', *deps.cmake_args,
            '-DOREACH_MEDIA_SOURCES=' + (sources / 'prepared/protocol').as_posix(),
            '-DOPENSSL_ROOT_DIR=' + prefix.as_posix(), '-DOPENSSL_USE_STATIC_LIBS=TRUE',
            '-DCURL_USE_STATIC_LIBS=TRUE', '-DEXPAT_USE_STATIC_LIBS=TRUE',
            '-DCMAKE_SHARED_LINKER_FLAGS=-Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384']
    execute(args, logs / 'configure.log', env=deps.env)
    execute(['cmake', '--build', builddir, '--parallel', '2'], logs / 'build.log', env=deps.env)
    output.mkdir(parents=True)
    shutil.copy2(builddir / 'liboreach_media_client.so', output / 'liboreach_media_client.so')
    audit_elf(output / 'liboreach_media_client.so', ndk / 'toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf', logs)
    shutil.copytree(prefix, output / 'prefix')
    shutil.copytree(sources / 'prepared/protocol', output / 'prepared/protocol')
    shutil.copytree(sources / 'sources/opus', output / 'sources/opus')
    collect_licenses(lock, sources / 'sources', output / 'licenses')
    package(lock_path, sources, output / 'corresponding-source')
    for name in ['CMakeCache.txt', 'compile_commands.json', 'build.ninja']:
        shutil.copy2(builddir / name, logs / name)
    shutil.copytree(logs, output / 'logs')
    shutil.copytree(work / 'dependency-build/logs', output / 'dependency-logs')
    info = build_info(lock, 'android-dependencies')
    info.update(status='built', abi=abi, api=24, ndk='28.2.13676358', platform_client='pending-owner55', platform_host='pending-owner56')
    dump(output / 'BUILD-INFO.json', info)
    checksum_directory(output)
    zip_tree(output, output.parent / (output.name + '-complete.zip'))


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--abi', choices=['arm64-v8a', 'x86_64'], required=True)
    p.add_argument('--ndk', type=Path, required=True)
    p.add_argument('--work', type=Path, required=True)
    p.add_argument('--output', type=Path, required=True)
    a = p.parse_args()
    build(a.abi, a.ndk.resolve(), a.work.resolve(), a.output.resolve())
