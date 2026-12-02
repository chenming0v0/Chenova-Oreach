# SPDX-License-Identifier: AGPL-3.0-only
"""GitHub UCRT64公共客户端/Windows sinks构建，独立暂存与源码装配。"""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys
from time import monotonic
from archive_io import inventory, sha256, zip_tree
from fetch_sources import fetch, verify_tree
from native_dependencies import Dependencies
from package_sources import package
from provenance import build_info, checksum_directory, collect_licenses, dependency_packages, require_cloud_windows, spdx
from source_lock import DEFAULT_LOCK, REPO, dump, load_lock
from windows_native_cache import bind_packages
from windows_dependencies import native, prepare
from windows_sunshine import execute


def stage_validation_binaries(builddir, runtime):
    runtime.mkdir(parents=True)
    expected = ['oreach_media_client.dll', 'oreach_windows_media.dll', 'oreach_protocol_client.exe',
                'abi_loader.exe', 'renderer_smoke.exe', 'input_roundtrip.exe', 'mode_probe_validation.exe']
    for name in expected:
        shutil.copy2(builddir / 'bin' / name, runtime / name)


def log_phase(name, started):
    now = monotonic()
    print(f'Windows native {name}: {now - started:.1f}s', flush=True)
    return now


def build(work, output, lock_path, expanded_lock=None):
    require_cloud_windows()
    lock = load_lock(lock_path)
    if work.exists() or output.exists():
        raise ValueError('客户端构建/产物目录必须不存在')
    logs = work / 'logs'; logs.mkdir(parents=True)
    info = build_info(lock, 'windows-native-clients')
    info.update(status='running', tests='pending', dependency_lock_mode='locked' if expanded_lock else 'bootstrap-review-required')
    dump(logs / 'BUILD-INFO.json', info)
    try:
        started = monotonic()
        info['checked_out_sha'] = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=REPO, text=True).strip()
        if info['checked_out_sha'] != info['source_sha']:
            raise ValueError('Windows native producer checkout 与 source SHA 不一致')
        info['windows_media_sources_sha256'] = sha256(REPO / 'engine/client/windows/sources.json')
        sources = work / 'source-snapshot'
        cache_root = os.environ.get('OREACH_NATIVE_DOWNLOADS')
        cache = Path(cache_root) if cache_root else None
        fetch(lock_path, sources, cache=cache / 'upstream' if cache else None)
        verify_tree(lock, sources)
        deps = work / 'dependencies'
        expanded = prepare(deps / 'msys2', expanded_lock, lock_path, cache=cache / 'msys2' if cache else None)
        started = log_phase('verified source and packages', started)
        if os.environ.get('OREACH_NATIVE_CCACHE'):
            bind_packages(expanded)
        prefix = work / 'prefix'
        Dependencies(sources, work / 'dependency-build', prefix, lock_path).build()
        started = log_phase('fixed dependencies', started)
        builddir = work / 'native-build'
        env = dict(os.environ)
        env['PKG_CONFIG_PATH'] = str(prefix / 'lib/pkgconfig')
        env['PKG_CONFIG_LIBDIR'] = str(prefix / 'lib/pkgconfig')
        env['PATH'] = str(prefix / 'bin') + os.pathsep + env['PATH']
        config = ['cmake', '-S', REPO / 'scripts/media/windows', '-B', builddir, '-G', 'Ninja',
                  '-DCMAKE_BUILD_TYPE=Release', '-DCMAKE_PREFIX_PATH=' + prefix.as_posix(),
                  '-DOPENSSL_ROOT_DIR=' + prefix.as_posix(), '-DFETCHCONTENT_FULLY_DISCONNECTED=ON',
                  '-DOREACH_MEDIA_SOURCES=' + (sources / 'prepared/protocol').as_posix()]
        dump(logs / 'configure-command.json', [str(x) for x in config])
        execute(config, logs / 'configure.log', env=env)
        execute(['cmake', '--build', builddir, '--parallel', '2'], logs / 'build.log', env=env)
        started = log_phase('client build and link', started)
        runtime = output / 'native'
        stage_validation_binaries(builddir, runtime)
        # 固定源码编出的媒体库及fixture工具，随后递归补齐真实工具链imports。
        for binary in (prefix / 'bin').iterdir():
            if binary.suffix.lower() in ('.dll', '.exe'):
                shutil.copy2(binary, runtime / binary.name)
        sys.path.insert(0, str(REPO / 'tests/media/windows-client'))
        from stage_runtime import stage_runtime
        stage_runtime(runtime, [prefix / 'bin', native('/ucrt64/bin')])
        for name in ['ffmpeg.exe', 'ffprobe.exe']:
            if not (runtime / name).is_file():
                raise ValueError('固定fixture工具缺失：' + name)
        collect_licenses(lock, sources / 'sources', output / 'licenses/upstream')
        shutil.copytree(deps / 'msys2/licenses', output / 'licenses/msys2')
        shutil.copy2(REPO / 'NOTICE.media.md', output / 'NOTICE.media.md')
        shutil.copy2(deps / 'msys2/expanded-lock.json', output / 'windows-expanded-lock.json')
        shutil.copytree(work / 'dependency-build/logs', deps / 'fixed-native-build')
        shutil.copy2(prefix / 'BUILD-INFO.json', deps / 'fixed-native-build/BUILD-INFO.json')
        package(lock_path, sources, output / 'corresponding-source', dependency_bundle=deps)
        info.update(status='built', toolchain='UCRT64', tools={name: subprocess.check_output(command, text=True).strip()
                    for name, command in {'gcc': ['gcc', '--version'], 'cmake': ['cmake', '--version'],
                                          'ninja': ['ninja', '--version']}.items()})
        dump(output / 'BUILD-INFO.json', info)
        dump(output / 'media-sbom.spdx.json', spdx(lock, info, dependency_packages(deps)))
        dump(output / 'file-manifest.json', inventory(output))
        for name in ['CMakeCache.txt', 'compile_commands.json', 'build.ninja']:
            shutil.copy2(builddir / name, logs / name)
        dump(logs / 'BUILD-INFO.json', info)
        shutil.copytree(logs, output / 'logs')
        checksum_directory(output)
        zip_tree(output, output.parent / (output.name + '-complete.zip'))
        log_phase('runtime staging and source bundle', started)
    except Exception as error:
        info.update(status='failed', error=str(error))
        dump(logs / 'BUILD-INFO.json', info)
        raise


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--work', type=Path, default=REPO / 'build/media-clients')
    p.add_argument('--output', type=Path, default=REPO / 'build/media-release-clients')
    p.add_argument('--lock', type=Path, default=DEFAULT_LOCK)
    p.add_argument('--expanded-lock', type=Path)
    a = p.parse_args()
    build(a.work.resolve(), a.output.resolve(), a.lock.resolve(), a.expanded_lock)
