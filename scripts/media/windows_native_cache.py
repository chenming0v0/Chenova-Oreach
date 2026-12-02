# SPDX-License-Identifier: AGPL-3.0-only
"""准备托管 UCRT64 编译缓存，记录真实编译次数与运行库摘要。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import zipfile

from archive_io import sha256
from fetch_sources import download_source
from provenance import require_cloud_windows
from source_lock import dump

UCRT_PREFIX = 'mingw-w64-ucrt-x86_64-'
COMPILER_PACKAGES = {UCRT_PREFIX + name for name in (
    'binutils', 'gcc', 'gcc-libs', 'gettext-runtime', 'gmp', 'isl', 'libiconv', 'mpc', 'mpfr', 'zlib', 'zstd',
)}
VERSION = '4.12.2'
ARCHIVE = f'ccache-{VERSION}-windows-x86_64.zip'
SHA256 = '82c1b130b25cc162531dc7a062dc5ea99349cd536bc9eba8a66d976802d66516'


def append(name, text):
    with Path(os.environ[name]).open('a', encoding='utf-8', newline='\n') as output:
        print(text, file=output)


def setup():
    require_cloud_windows()
    temp = Path(os.environ['RUNNER_TEMP'])
    folder = temp / 'oreach-ccache-tool'
    folder.mkdir(exist_ok=True)
    archive = folder / ARCHIVE
    download_source(f'https://github.com/ccache/ccache/releases/download/v{VERSION}/{ARCHIVE}', archive, SHA256, 'ccache')
    with zipfile.ZipFile(archive) as package:
        member, = [name for name in package.namelist() if name.rsplit('/', 1)[-1] == 'ccache.exe']
        with package.open(member) as src, (folder / 'ccache.exe').open('wb') as dst:
            shutil.copyfileobj(src, dst)
    installed = subprocess.check_output(['pacman', '-Q'], text=True, encoding='utf-8')
    ucrt_packages = sorted(line for line in installed.splitlines() if line.startswith(UCRT_PREFIX))
    package_bytes = '\n'.join(ucrt_packages).encode()
    append('GITHUB_OUTPUT', 'msys_packages=' + hashlib.sha256(package_bytes).hexdigest())
    compiler_packages = [line for line in ucrt_packages if line.split()[0] in COMPILER_PACKAGES]
    compiler = hashlib.sha256('\n'.join([SHA256, *compiler_packages]).encode())
    for args in (['gcc', '-dumpmachine'], ['gcc', '-dumpfullversion'], ['ld', '--version']):
        compiler.update(subprocess.check_output(args))
    append('GITHUB_OUTPUT', 'compiler=' + compiler.hexdigest())
    toolchain = compiler.copy()
    toolchain.update(package_bytes)
    for args in (['cmake', '--version'], ['ninja', '--version']):
        toolchain.update(subprocess.check_output(args))
    for key in ('ImageOS', 'ImageVersion', 'RUNNER_ARCH', 'CFLAGS', 'CXXFLAGS', 'CPPFLAGS', 'LDFLAGS'):
        toolchain.update(f'{key}={os.environ.get(key, "")}\n'.encode())
    append('GITHUB_OUTPUT', 'toolchain=' + toolchain.hexdigest())
    append('GITHUB_PATH', str(folder))
    append('GITHUB_ENV', 'OREACH_NATIVE_CCACHE=1')
    append('GITHUB_ENV', 'CCACHE_DIR=' + (temp / 'oreach-ccache').as_posix())
    append('GITHUB_ENV', 'OREACH_NATIVE_DOWNLOADS=' + (temp / 'oreach-downloads').as_posix())


def bind_packages(expanded):
    # 编译器和汇编器取本轮验签包的身份。SDK 头文件由 ccache 核对预处理内容，CRT 每轮重新链接。
    packages = sorted((p['name'], p['binary']['sha256']) for p in expanded['packages']
                      if p['name'] in COMPILER_PACKAGES)
    key = hashlib.sha256(json.dumps([expanded['mode'], SHA256, packages]).encode()).hexdigest()
    print('Verified UCRT64 compiler cache namespace ' + key, flush=True)
    os.environ['CCACHE_NAMESPACE'] = key
    append('GITHUB_ENV', 'CCACHE_NAMESPACE=' + key)


def counters():
    values = dict(line.split() for line in subprocess.check_output(['ccache', '--print-stats'], text=True).splitlines())
    return {k: int(values[k]) for k in ('direct_cache_hit', 'preprocessed_cache_hit', 'cache_miss')}


def report():
    require_cloud_windows()
    values = counters()
    runtime = Path('build/media-release-clients/native')
    binaries = {p.name: sha256(p) for p in sorted(runtime.iterdir()) if p.suffix.lower() in ('.dll', '.exe')}
    data = dict(stats=values, binaries=binaries, package_namespace=os.environ['CCACHE_NAMESPACE'])
    dump(Path('build/media-hosted-evidence/native-cache.json'), data)
    print('Native cache ' + json.dumps(data, sort_keys=True))
    append('GITHUB_STEP_SUMMARY', f"UCRT64 ccache `{VERSION}` · {values} · {len(binaries)} DLL/EXE")


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['setup', 'report'])
    if parser.parse_args().action == 'setup':
        setup()
    else:
        report()
