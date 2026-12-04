#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""GitHub 云端 Android sink 构建入口；不改应用 Gradle 或顶层工程。"""
import argparse
import os
import shutil
import subprocess
from pathlib import Path

REPO = Path(__file__).resolve().parents[3]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--abi', choices=['arm64-v8a', 'x86_64'], required=True)
    parser.add_argument('--opus-source', type=Path, required=True)
    parser.add_argument('--ndk', type=Path, required=True)
    parser.add_argument('--tests', action='store_true')
    args = parser.parse_args()
    if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted':
        raise SystemExit('仅允许 GitHub hosted 云端构建；禁止在本机执行')
    ndk = args.ndk.resolve()
    if '28.2.13676358' not in (ndk / 'source.properties').read_text():
        raise SystemExit('NDK 必须为 28.2.13676358')
    opus = args.opus_source.resolve()
    if not (opus / 'include/opus_multistream.h').is_file():
        raise SystemExit('请先按 third_party/media/upstreams.lock.json 下载校验 Opus 1.6.1')
    build = REPO / 'build/android-media' / args.abi
    subprocess.run(['cmake', '-S', str(REPO / 'engine/client/android'), '-B', str(build), '-G', 'Ninja',
                    '-DCMAKE_BUILD_TYPE=RelWithDebInfo', f'-DCMAKE_TOOLCHAIN_FILE={ndk}/build/cmake/android.toolchain.cmake',
                    f'-DANDROID_ABI={args.abi}', '-DANDROID_PLATFORM=android-24', '-DANDROID_STL=c++_shared',
                    '-DBUILD_SHARED_LIBS=OFF', f'-DOREACH_OPUS_SOURCE={opus}',
                    '-DOREACH_ANDROID_MEDIA_TESTS=' + ('ON' if args.tests else 'OFF')], check=True)
    subprocess.run(['cmake', '--build', str(build), '--parallel', '2'], check=True)
    main_libs = REPO / 'androidApp/build/generated/jniLibs' / args.abi
    main_libs.mkdir(parents=True, exist_ok=True)
    shutil.copy2(build / 'liboreach_android_media.so', main_libs)
    triple = 'aarch64-linux-android' if args.abi == 'arm64-v8a' else 'x86_64-linux-android'
    runtime = ndk / 'toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib' / triple / 'libc++_shared.so'
    destination = main_libs / runtime.name
    if destination.exists() and destination.read_bytes() != runtime.read_bytes():
        raise SystemExit('libc++_shared.so 与同 NDK 产物冲突；由构建 owner 统一版本')
    shutil.copy2(runtime, destination)
    if args.tests:
        test_libs = REPO / 'androidApp/build/generated/androidMediaTestJni' / args.abi
        test_libs.mkdir(parents=True, exist_ok=True)
        shutil.copy2(build / 'tests/liboreach_android_media_test.so', test_libs)
        subprocess.run(['python3', str(Path(__file__).with_name('make_fixtures.py')), '--output',
                        str(REPO / 'androidApp/build/generated/androidMediaTestAssets/android-media')], check=True)
    readelf = ndk / 'toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf'
    for library in [main_libs / 'liboreach_android_media.so', destination]:
        subprocess.run([str(readelf), '-lW', str(library)], check=True)
        subprocess.run([str(readelf), '-dW', str(library)], check=True)
    print('sink native 产物已生成；应用 Rust/UniFFI、Gradle source sets 与设备测试按 README 接线')


if __name__ == '__main__':
    main()
