# SPDX-License-Identifier: AGPL-3.0-only
"""在云端从当前Go锁构建内嵌tsnet；本机禁止调用。"""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys
from common import REPO, copy_unique, dump, identity, require_cloud


def build(target, output, ndk=None):
    require_cloud()
    output = output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    root = REPO / 'engine/native/tsnet'
    env = dict(os.environ, CGO_ENABLED='1', GOTOOLCHAIN='local', GOFLAGS='-mod=readonly -tags=ts_omit_logtail',
               TS_NO_LOGS_NO_SUPPORT='true', GOOS='windows' if target == 'windows' else 'android',
               GOARCH='arm64' if target == 'arm64-v8a' else 'amd64')
    args = [sys.executable, str(root / 'ci/go.py'), 'build', '-trimpath', '-buildvcs=false', '-buildmode=c-shared']
    if target == 'windows':
        name = 'oreach_tsnet.dll'
        if not env.get('CC'):
            raise ValueError('需要既有固定LLVM-MinGW工具链提供CC')
    else:
        if ndk is None:
            raise ValueError('Android需要固定NDK路径')
        triple = 'aarch64-linux-android24' if target == 'arm64-v8a' else 'x86_64-linux-android24'
        env['CC'] = str(ndk / 'toolchains/llvm/prebuilt/linux-x86_64/bin' / (triple + '-clang'))
        name = 'liboreach_tsnet.so'
        args += ['-ldflags=-extldflags=-Wl,-z,max-page-size=16384,-z,common-page-size=16384,-soname,liboreach_tsnet.so']
    args += ['-o', str(output / name), '.']
    subprocess.run(args, cwd=root, env=env, check=True)
    subprocess.run([sys.executable, str(root / 'ci/sources.py'), str(output / 'sources')], cwd=root, env=env, check=True)
    if target == 'windows':
        shutil.copytree(root / 'dist/licenses/llvm-mingw', output / 'sources/licenses/llvm-mingw')
    else:
        copy_unique(ndk / 'NOTICE', output / 'sources/licenses/ndk/NOTICE')
    dump(output / 'BUILD-INFO.json', dict(identity(), status='built', target=target,
                                        command=args, min_android_api=24 if target != 'windows' else None))


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--target', choices=['windows', 'arm64-v8a', 'x86_64'], required=True)
    p.add_argument('--output', type=Path, required=True)
    p.add_argument('--ndk', type=Path)
    a = p.parse_args()
    build(a.target, a.output, a.ndk)
