# SPDX-License-Identifier: AGPL-3.0-only
"""真实编译Android Sunshine host与局部ABI可执行文件，保存链接及ELF证据。"""
import shutil
import subprocess
import sys
from source_lock import REPO, dump
from windows_sunshine import execute


def build_host(deps, snapshot, work, logs):
    logs.mkdir(parents=True)
    prefix = deps.prefix
    source = snapshot / 'sources'
    args = ['cmake', '-S', REPO / 'engine/host/android', '-B', work, '-G', 'Ninja', *deps.cmake_args,
            '-DANDROID_STL=c++_shared', '-DCMAKE_EXPORT_COMPILE_COMMANDS=ON',
            '-DOREACH_SUNSHINE_SOURCE_DIR=' + str(snapshot / 'prepared/sunshine-android-base'),
            '-DOREACH_SUNSHINE_COMMON_C_DIR=' + str(source / 'sunshine-common-c'),
            '-DOREACH_NANORS_DIR=' + str(source / 'nanors-a9b1636f9c'),
            '-DOREACH_SIMPLE_WEB_SERVER_DIR=' + str(source / 'simple-web-server'),
            '-DOREACH_SUNSHINE_ENET_INCLUDE_DIR=' + str(prefix / 'include'),
            '-DOREACH_SUNSHINE_ENET_LIBRARY=' + str(prefix / 'lib/libenet.a'),
            '-DOREACH_FFMPEG_INCLUDE_DIR=' + str(prefix / 'include'),
            '-DOPUS_INCLUDE_DIR=' + str(prefix / 'include'), '-DOPUS_LIBRARY=' + str(prefix / 'lib/libopus.a'),
            '-DOPENSSL_ROOT_DIR=' + str(prefix), '-DCURL_USE_STATIC_LIBS=TRUE']
    dump(logs / 'configure-command.json', [str(x) for x in args])
    try:
        execute(args, logs / 'configure.log', env=deps.env)
        # 尽量完成其余编译单元，单次云端失败可同时收集后续真实诊断。
        execute(['cmake', '--build', work, '--parallel', '2', '--verbose', '--', '-k', '0'],
                logs / 'build.log', env=deps.env)
    finally:
        for name in ('CMakeCache.txt', 'compile_commands.json', 'build.ninja', 'host-link.map'):
            if (work / name).is_file():
                shutil.copy2(work / name, logs / name)
    tools = deps.ndk / 'toolchains/llvm/prebuilt/linux-x86_64/bin'
    binary = work / 'liboreach_android_host.so'
    execute([tools / 'llvm-nm', '-D', '--defined-only', binary], logs / 'symbols.txt')
    execute([tools / 'llvm-readelf', '-dW', '-lW', binary], logs / 'elf.txt')
    execute([sys.executable, '-B', REPO / 'tests/media/android-host/check_exports.py',
             logs / 'symbols.txt', logs / 'elf.txt'], logs / 'elf-audit.log')
    # 该可执行文件只在后续云端AVD/arm64设备运行。
    target = 'aarch64-linux-android24' if deps.abi == 'arm64-v8a' else 'x86_64-linux-android24'
    execute([tools / (target + '-clang'), '-std=gnu11', '-Wl,-z,max-page-size=16384',
             '-I' + str(REPO / 'engine/native/include'), REPO / 'tests/media/android-host/abi_smoke.c',
             '-ldl', '-o', work / 'host-abi-smoke'], logs / 'abi-build.log')
    return binary
