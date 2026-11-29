# SPDX-License-Identifier: AGPL-3.0-only
"""双ABI真实构建公共协议、Android sink与Sunshine host，归档完整来源。"""
import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from android_host import build_host
from android_host_dependencies import build_host_dependencies
from archive_io import zip_tree
from fetch_sources import fetch
from native_dependencies import Dependencies, require_cloud
from package_sources import package
from provenance import build_info, checksum_directory, collect_licenses, spdx
from source_lock import DEFAULT_LOCK, REPO, dump, load_lock
from windows_sunshine import execute


def audit_elf(binary, readelf, output, shared_runtime=False, bundled=()):
    output.mkdir(parents=True, exist_ok=True)
    segments = subprocess.check_output([str(readelf), '-lW', str(binary)], text=True)
    dynamic = subprocess.check_output([str(readelf), '-dW', str(binary)], text=True)
    (output / 'elf-segments.txt').write_text(segments, encoding='utf-8')
    (output / 'elf-dynamic.txt').write_text(dynamic, encoding='utf-8')
    loads = [line.split()[-1] for line in segments.splitlines() if line.strip().startswith('LOAD ')]
    if not loads or any(int(value, 16) < 16384 for value in loads):
        raise ValueError('公共协议DSO未满足16KiB段对齐')
    needed = re.findall(r'\(NEEDED\).*?\[(.*?)\]', dynamic)
    allowed = {'libc.so', 'libm.so', 'libdl.so', 'liblog.so', 'libandroid.so'}
    allowed.update(bundled)
    if shared_runtime:
        allowed.add('libc++_shared.so')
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
    build_host_dependencies(deps)
    host_library = build_host(deps, sources, work / 'host', logs / 'host')
    builddir = work / 'protocol'
    args = ['cmake', '-S', REPO / 'scripts/media/android', '-B', builddir, '-G', 'Ninja', *deps.cmake_args,
            '-DOREACH_MEDIA_SOURCES=' + (sources / 'prepared/protocol').as_posix(),
            '-DOPENSSL_ROOT_DIR=' + prefix.as_posix(), '-DOPENSSL_USE_STATIC_LIBS=TRUE',
            '-DCURL_USE_STATIC_LIBS=TRUE', '-DEXPAT_USE_STATIC_LIBS=TRUE',
            '-DCMAKE_SHARED_LINKER_FLAGS=-Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384']
    execute(args, logs / 'configure.log', env=deps.env)
    execute(['cmake', '--build', builddir, '--parallel', '2'], logs / 'build.log', env=deps.env)
    tools = ndk / 'toolchains/llvm/prebuilt/linux-x86_64/bin'
    target = 'aarch64-linux-android24' if abi == 'arm64-v8a' else 'x86_64-linux-android24'
    execute([tools / (target + '-clang'), '-std=gnu11', '-Wl,-z,max-page-size=16384',
             '-I' + str(REPO / 'engine/native/include'), REPO / 'tests/media/protocol/protocol_client.c',
             '-L' + str(builddir), '-loreach_media_client', '-o', work / 'protocol-abi'], logs / 'protocol-abi-build.log')
    execute([sys.executable, '-B', REPO / 'tests/media/android-client/cloud_build.py', '--abi', abi,
             '--ndk', ndk, '--opus-source', sources / 'sources/opus', '--tests'], logs / 'android-client-build.log')
    output.mkdir(parents=True)
    native = REPO / 'androidApp/build/generated/jniLibs' / abi
    for library in (builddir / 'liboreach_media_client.so', host_library):
        shutil.copy2(library, output / library.name)
        shutil.copy2(library, native / library.name)
    for name in ('liboreach_android_media.so', 'libc++_shared.so'):
        shutil.copy2(native / name, output / name)
    shutil.copy2(work / 'host/host-abi-smoke', output / 'host-abi-smoke')
    shutil.copy2(work / 'protocol-abi', output / 'protocol-abi')
    shutil.copytree(REPO / 'androidApp/build/generated/androidMediaTestJni' / abi, output / 'test-jni')
    shutil.copytree(REPO / 'androidApp/build/generated/androidMediaTestAssets', output / 'test-assets')
    for library in output.glob('*.so'):
        audit_elf(library, tools / 'llvm-readelf', logs / 'elf' / library.name,
                  shared_runtime=library.name != 'liboreach_media_client.so')
    for library in (output / 'test-jni').glob('*.so'):
        audit_elf(library, tools / 'llvm-readelf', logs / 'elf' / library.name, shared_runtime=True,
                  bundled={'liboreach_android_media.so'})
    avc = work / 'avc-test'; avc.mkdir()
    execute(['javac', '-d', avc, REPO / 'engine/host/android/java/io/github/chenming0v0/oreach/media/host/AvcAccessUnits.java',
             REPO / 'tests/media/android-host/AvcAccessUnitsTest.java'], logs / 'avc-compile.log')
    execute(['java', '-cp', avc, 'io.github.chenming0v0.oreach.media.host.AvcAccessUnitsTest'], logs / 'avc-test.log')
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
    info.update(status='built', abi=abi, api=24, ndk='28.2.13676358', platform_client='built', platform_host='built',
                runtime_tests='pending-cloud-avd', avc_jvm='passed')
    dump(output / 'BUILD-INFO.json', info)
    dump(output / 'media-sbom.spdx.json', spdx(lock, info))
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
