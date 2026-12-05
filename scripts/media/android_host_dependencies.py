# SPDX-License-Identifier: AGPL-3.0-only
"""补齐Sunshine Android核心使用的静态PIC依赖及真实FFmpeg生成头。"""
import shutil
from archive_io import inventory
from provenance import build_info, checksum_directory
from source_lock import dump


def compile_host_dependencies(deps):
    if not deps.abi or not deps.ndk:
        raise ValueError('Android host依赖需要固定NDK工具链')
    deps.cmake('boost', deps.sources / 'boost', [
        '-DBUILD_SHARED_LIBS=OFF', '-DBUILD_TESTING=OFF', '-DCMAKE_CXX_STANDARD=17',
        '-DBOOST_INCLUDE_LIBRARIES=log;filesystem;thread;chrono;atomic;date_time;asio;process;property_tree;format;endian;uuid',
        '-DBOOST_LOG_WITHOUT_IPC=ON', '-DBOOST_LOG_WITHOUT_SYSLOG=ON',
        '-DBOOST_LOG_USE_REGEX_BACKEND=std::regex', '-DBOOST_ENABLE_PYTHON=OFF', '-DBOOST_ENABLE_MPI=OFF'])
    deps.cmake('host-enet', deps.sources / 'enet-98dbb897ac', [
        '-DBUILD_SHARED_LIBS=OFF', '-DENET_BUILD_TESTS=OFF', '-DCMAKE_POLICY_VERSION_MINIMUM=3.5'])
    # 此固定ENet的install规则使用lib/static，统一对外前缀路径。
    shutil.copy2(deps.prefix / 'lib/static/libenet.a', deps.prefix / 'lib/libenet.a')
    deps.cmake('nlohmann-json', deps.sources / 'nlohmann-json', ['-DJSON_BuildTests=OFF', '-DJSON_Install=ON'])
    ffmpeg_headers(deps)


def build_host_dependencies(deps):
    compile_host_dependencies(deps)
    for name in ('lib/libenet.a', 'lib/libopus.a', 'lib/libssl.a', 'lib/libcrypto.a', 'lib/libcurl.a',
                 'lib/libboost_log.a', 'include/libavutil/avconfig.h', 'include/libavcodec/avcodec.h'):
        if not (deps.prefix / name).is_file():
            raise ValueError('缺少host固定依赖产物：' + name)
    info = build_info(deps.lock, 'android-host-dependencies')
    ids = {'boost', 'enet-98dbb897ac', 'nlohmann-json', 'ffmpeg-946fcce07b', 'openssl', 'curl', 'opus', 'expat'}
    info.update(status='built', abi=deps.abi, static_pic=True, files=inventory(deps.prefix), commands=deps.commands,
                components={p['id']: {'revision': p['revision'], 'license': p['license'], 'build_options': p['build_options']}
                            for p in deps.lock['packages'] if p['id'] in ids})
    dump(deps.prefix / 'BUILD-INFO.json', info)
    checksum_directory(deps.prefix)


def ffmpeg_headers(deps):
    source = deps.work / 'ffmpeg-headers-source'
    shutil.copytree(deps.sources / 'ffmpeg-946fcce07b', source)
    toolchain = deps.ndk / 'toolchains/llvm/prebuilt/linux-x86_64'
    tools = toolchain / 'bin'
    triple, arch = ('aarch64-linux-android', 'aarch64') if deps.abi == 'arm64-v8a' else ('x86_64-linux-android', 'x86_64')
    # configure真正探测NDK目标；安装其公共/生成头，不伪造avconfig.h。
    deps.run(['bash', './configure', '--prefix=' + str(deps.prefix), '--target-os=android', '--arch=' + arch,
              '--enable-cross-compile', '--sysroot=' + str(toolchain / 'sysroot'),
              '--cc=' + str(tools / (triple + '24-clang')), '--cxx=' + str(tools / (triple + '24-clang++')),
              '--ar=' + str(tools / 'llvm-ar'), '--ranlib=' + str(tools / 'llvm-ranlib'),
              '--nm=' + str(tools / 'llvm-nm'), '--strip=' + str(tools / 'llvm-strip'),
              '--disable-autodetect', '--disable-everything', '--disable-programs', '--disable-doc',
              '--disable-debug', '--disable-network', '--disable-asm', '--disable-shared', '--enable-static',
              '--enable-pic', '--disable-avdevice', '--disable-avformat', '--disable-avfilter',
              '--disable-swresample', '--enable-avcodec', '--enable-avutil', '--enable-swscale'],
             'ffmpeg-headers-configure', source)
    deps.run(['make', 'install-headers'], 'ffmpeg-headers-install', source)
    shutil.copy2(source / 'ffbuild/config.mak', deps.logs / 'ffmpeg-headers-config.mak')
    shutil.copy2(source / 'ffbuild/config.log', deps.logs / 'ffmpeg-headers-config.log')
