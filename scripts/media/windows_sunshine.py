# SPDX-License-Identifier: AGPL-3.0-only
"""沿固定 Sunshine UCRT64 CMake 入口构建内部 host，并审核实际编译与 PE 依赖。"""
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from archive_io import download, extract_tar, inventory, sha256, zip_tree
from fetch_sources import fetch, verify_tree
from cmake_sources import prepare_cpm
from npm_sources import collect as collect_npm
from package_sources import package
from provenance import build_info, checksum_directory, collect_licenses, dependency_packages, require_cloud_windows, spdx
from source_lock import REPO, dump, load_lock
from windows_dependencies import native, prepare


def execute(command, log, cwd=None, env=None):
    print(subprocess.list2cmdline([str(c) for c in command]), flush=True)
    with log.open('w', encoding='utf-8') as out:
        proc = subprocess.Popen([str(c) for c in command], cwd=cwd, env=env, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace')
        for line in proc.stdout:
            print(line, end='', flush=True); out.write(line)
        if proc.wait():
            raise RuntimeError(f'命令失败：{command[0]}，日志：{log}')


def audit_compile(build, lock):
    cache = (build / 'CMakeCache.txt').read_text(encoding='utf-8')
    for option in ['LIBVIRTUALHID_BUILD_WINDOWS_DRIVER', 'LIBVIRTUALHID_BUILD_WINDOWS_BROKER',
                   'LIBVIRTUALHID_BUILD_MACOS_BROKER', 'LIBVIRTUALHID_BUILD_TOOLS']:
        if not re.search(r'^' + option + r':BOOL=OFF$', cache, re.M):
            raise ValueError(f'SAL 排除选项未生效：{option}')
    entries = json.loads((build / 'compile_commands.json').read_text(encoding='utf-8'))
    forbidden = lock['distribution_excludes']['libvirtualhid']
    compiled = [e['file'].replace('\\', '/').lower() for e in entries]
    for name in compiled:
        if any('/libvirtualhid/' + x.lower() in name for x in forbidden):
            raise ValueError(f'SAL 源文件进入编译：{name}')
    if not any('/libvirtualhid/src/platform/windows/windows_backend.cpp' in n for n in compiled):
        raise ValueError('未发现实际 MIT Windows 输入后端')
    return {'compile_units': len(entries), 'sal_units': [], 'driver_broker_tools': 'OFF'}


def collect_runtime(stage, logs):
    ucrt = native('/ucrt64/bin')
    system = Path(os.environ['SystemRoot']) / 'System32'
    pending = list(stage.rglob('*.exe')) + list(stage.rglob('*.dll'))
    seen, records = set(), []
    # OpenSSL 以 LoadLibrary 加载 zlib1.dll，无法仅从 PE import table 发现。
    zlib = ucrt / 'zlib1.dll'
    if not zlib.is_file():
        raise ValueError('缺少 OpenSSL 的 zlib1.dll 运行依赖')
    shutil.copy2(zlib, stage / zlib.name); pending.append(stage / zlib.name)
    while pending:
        binary = pending.pop()
        if binary.resolve() in seen:
            continue
        seen.add(binary.resolve())
        imports = subprocess.check_output(['objdump', '-p', str(binary)], text=True, encoding='utf-8', errors='strict')
        dlls = re.findall(r'DLL Name:\s*(\S+)', imports)
        if not dlls:
            raise ValueError(f'PE import table 为空：{binary}')
        for dll in dlls:
            if dll.lower().startswith(('api-ms-win-', 'ext-ms-win-')) or (system / dll).is_file():
                origin = 'Windows-System32'
            else:
                dest = stage / dll
                if not dest.is_file():
                    src = ucrt / dll
                    if not src.is_file():
                        raise ValueError(f'未打包的 PE 依赖：{binary.name} -> {dll}')
                    shutil.copy2(src, dest)
                pending.append(dest); origin = 'bundled-ucrt64'
            records.append({'binary': binary.relative_to(stage).as_posix(), 'dependency': dll, 'origin': origin})
    dump(logs / 'pe-dependencies.json', records)
    for p in stage.rglob('*'):
        if p.is_file() and (p.suffix.lower() in ('.sys', '.msi', '.inf') or 'broker' in p.name.lower()):
            raise ValueError(f'禁止分发的驱动/broker 产物：{p}')


def build(lock_path, work, output, profile, expanded_lock=None):
    require_cloud_windows()
    lock = load_lock(lock_path)
    if work.exists() or output.exists():
        raise ValueError('构建/产物目录必须不存在，禁止复用历史成功结果')
    work.mkdir(parents=True)
    logs = work / 'logs'; logs.mkdir()
    info = build_info(lock, 'windows-sunshine')
    info.update({'profile': profile, 'status': 'running', 'toolchain': 'MSYS2-UCRT64',
                 'upstream_revision': next(p['revision'] for p in lock['packages'] if p['id'] == 'sunshine')})
    dump(logs / 'BUILD-INFO.json', info)
    try:
        sources = work / 'source-snapshot'
        fetch(lock_path, sources)
        verify_tree(lock, sources)
        deps = work / 'dependencies'
        prepare(deps / 'msys2', expanded_lock, lock_path)
        working_sources = work / 'working-sources'
        shutil.copytree(sources / 'sources', working_sources)
        source = working_sources / 'sunshine'
        from integrated_sources import verify_host, HOST
        verify_host(source)
        info.update({'controlled_host_integration': 3,
                     'controlled_host_patch_sha256': sha256(HOST / '0001-oreach-controlled-host.patch'),
                     'controlled_host_files_sha256': sha256(HOST / 'patch-hashes.json')})
        dump(logs / 'BUILD-INFO.json', info)
        execute([sys.executable, '-B', HOST / 'apply_patch.py', '--source', source, '--check'],
                logs / 'controlled-host-patch.log')
        execute(['patch', '--batch', '--forward', '--fuzz=0', '-p1', '-d', str(source.resolve()),
                 '-i', str((HOST / '0002-session-display-switch.patch').resolve())],
                logs / 'session-display-switch.log')
        npm_records = collect_npm(source, deps / 'npm', working_sources, lock_path)
        prepared = work / 'ffmpeg-prepared'
        ff = lock['windows']['ffmpeg']
        archive = deps / 'ffmpeg' / 'Windows-AMD64-ffmpeg.tar.gz'
        download(ff['url'], archive, ff['sha256'])
        extract_tar(archive, prepared, strip_root=False)
        ffroot = prepared / 'ffmpeg'
        for name in ['lib/libavcodec.a', 'lib/libavutil.a', 'lib/libswscale.a', 'lib/libcbs.a', 'lib/libx264.a']:
            if not (ffroot / name).is_file():
                raise ValueError(f'固定 FFmpeg 产物缺失：{name}')
        if not (ffroot / 'share/licenses').is_dir():
            raise ValueError('固定 FFmpeg 产物缺少许可证目录')
        shutil.copytree(ffroot / 'share/licenses', deps / 'ffmpeg/licenses')
        dump(deps / 'ffmpeg/expanded-lock.json', ff)
        # 让 npm ci --offline 仅使用已按 SRI 归档的固定 tarball。
        npm = shutil.which('npm.cmd')
        if not npm:
            raise ValueError('需要官方 Windows Node.js/npm.cmd，不能使用 MSYS2 Node')
        env = dict(os.environ)
        env['npm_config_cache'] = str(work / 'npm-cache')
        for index, record in enumerate(npm_records):
            execute(['cmd.exe', '/d', '/c', 'call', npm, 'cache', 'add', str(deps / 'npm' / record['archive']), '--ignore-scripts'],
                    logs / f'npm-cache-{index}.log', env=env)
        builddir = work / 'sunshine-build'
        config = ['cmake', '-S', source, '-B', builddir, '-G', 'Ninja',
                  '-DCMAKE_BUILD_TYPE=' + ('Release' if profile == 'release' else 'Debug'),
                  '-DSUNSHINE_ASSETS_DIR=assets', '-DBUILD_DOCS=OFF', '-DBUILD_TESTS=OFF', '-DBUILD_WERROR=OFF',
                  '-DSUNSHINE_ENABLE_TRAY=OFF', '-DSUNSHINE_USE_STATIC_QT=OFF',
                  '-DLIBVIRTUALHID_BUILD_WINDOWS_DRIVER=OFF', '-DLIBVIRTUALHID_BUILD_WINDOWS_BROKER=OFF',
                  '-DLIBVIRTUALHID_BUILD_MACOS_BROKER=OFF', '-DLIBVIRTUALHID_BUILD_TOOLS=OFF',
                  '-DLIBVIRTUALHID_INSTALL=OFF', '-DLIBVIRTUALHID_ENABLE_PACKAGING=OFF',
                  '-DNPM_OFFLINE=ON', '-DNPM=' + npm.replace('\\', '/'),
                  '-DFFMPEG_PREPARED_BINARIES=' + ffroot.as_posix(),
                  '-DSUNSHINE_PUBLISHER_NAME=Chenova Oreach',
                  '-DSUNSHINE_PUBLISHER_WEBSITE=https://github.com/chenming0v0/Chenova-Oreach',
                  '-DSUNSHINE_PUBLISHER_ISSUE_URL=https://github.com/chenming0v0/Chenova-Oreach/issues',
                  '-DCMAKE_DISABLE_FIND_PACKAGE_Git=TRUE', '-DFETCHCONTENT_FULLY_DISCONNECTED=ON']
        prepare_cpm(lock, working_sources, logs)
        env.update({'BRANCH': 'control2', 'BUILD_VERSION': '2026.1129.0', 'COMMIT': info['upstream_revision']})
        dump(logs / 'build-commands.json', {'configure': [str(c) for c in config],
                                          'build': ['cmake', '--build', str(builddir), '--parallel', '2']})
        execute(config, logs / 'configure.log', env=env)
        audit = audit_compile(builddir, lock)
        execute(['cmake', '--build', builddir, '--parallel', '2'], logs / 'build.log', env=env)
        headers = subprocess.check_output(['ninja', '-C', str(builddir), '-t', 'deps'], text=True, encoding='utf-8', errors='replace')
        (logs / 'compiled-header-dependencies.txt').write_text(headers, encoding='utf-8')
        normalized = headers.replace('\\', '/').lower()
        for path in lock['distribution_excludes']['libvirtualhid']:
            if '/libvirtualhid/' + path.lower() in normalized:
                raise ValueError(f'SAL 头文件进入实际编译：{path}')
        stage = work / 'runtime'
        execute(['cmake', '--install', builddir, '--prefix', stage], logs / 'install.log', env=env)
        if not (stage / 'sunshine.exe').is_file() or not (stage / 'assets/web/index.html').is_file():
            raise ValueError('Sunshine 或 Web UI 产物缺失')
        if not any((stage / 'assets/shaders').rglob('*')):
            raise ValueError('运行 shaders 缺失')
        execute([sys.executable, '-B', HOST / 'stage.py', '--source', source,
                 '--build', builddir, '--output', stage], logs / 'controlled-host-stage.log')
        collect_runtime(stage, logs)
        collect_licenses(lock, sources / 'sources', stage / 'licenses/upstream')
        shutil.copytree(deps / 'msys2/licenses', stage / 'licenses/msys2')
        shutil.copytree(deps / 'npm/licenses', stage / 'licenses/npm')
        shutil.copytree(deps / 'ffmpeg/licenses', stage / 'licenses/ffmpeg')
        for component in ['msys2', 'npm', 'ffmpeg']:
            shutil.copy2(deps / component / 'expanded-lock.json', stage / ('expanded-lock-' + component + '.json'))
        shutil.copy2(REPO / 'NOTICE.media.md', stage / 'NOTICE.media.md')
        info['tools'] = {tool: subprocess.check_output(command, text=True, encoding='utf-8').strip() for tool, command in {
            'cmake': ['cmake', '--version'], 'ninja': ['ninja', '--version'], 'gcc': ['gcc', '--version'],
            'node': ['node', '--version'], 'npm': ['cmd.exe', '/d', '/c', 'call', npm, '--version']}.items()}
        info.update({'status': 'built', 'sal_audit': audit, 'dependency_lock_mode': 'locked' if expanded_lock else 'bootstrap-review-required'})
        dump(stage / 'BUILD-INFO.json', info)
        dump(stage / 'media-sbom.spdx.json', spdx(lock, info, dependency_packages(deps)))
        dump(stage / 'file-manifest.json', inventory(stage))
        checksum_directory(stage)
        output.mkdir(parents=True)
        zip_tree(stage, output / 'sunshine-windows-x64-portable.zip')
        package(lock_path, sources, output / 'corresponding-source', dependency_bundle=deps)
        shutil.copytree(logs, output / 'logs')
        for file in ['CMakeCache.txt', 'compile_commands.json', 'install_manifest.txt', 'build.ninja']:
            shutil.copy2(builddir / file, output / 'logs' / file)
        dump(output / 'BUILD-INFO.json', info)
        dump(output / 'logs/BUILD-INFO.json', info)
        shutil.copy2(deps / 'msys2/expanded-lock.json', output / 'windows-expanded-lock.json')
        checksum_directory(output)
        zip_tree(output, output.parent / (output.name + '-complete.zip'))
    except Exception as error:
        info.update({'status': 'failed', 'error': str(error)})
        dump(logs / 'BUILD-INFO.json', info)
        raise
