# SPDX-License-Identifier: AGPL-3.0-only
"""用发行归档的固定原生依赖源码重编本版发生变化的媒体库。"""
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts/media'))
from android_host_dependencies import compile_host_dependencies
from cmake_sources import prepare_cpm
from native_dependencies import Dependencies
from windows_sunshine import collect_runtime

WORK = ROOT / 'build/beta-native'
SOURCES = ROOT / 'build/beta-inputs/media-sources'
UPSTREAM = SOURCES / 'upstream'
OUTPUT = ROOT / 'build/beta-platform'

def configure(source, build, options, env=None):
    subprocess.run(['cmake', '-S', str(source), '-B', str(build), '-G', 'Ninja', *options], env=env, check=True)

def compile_target(build, target, env=None):
    subprocess.run(['cmake', '--build', str(build), '--target', target, '--parallel', '3'], env=env, check=True)

def android():
    ndk = Path(os.environ['ANDROID_HOME']) / 'ndk/28.2.13676358'
    prefix = WORK / 'prefix'
    abi = os.environ.get('ANDROID_ABI', 'arm64-v8a')
    deps = Dependencies(SOURCES, WORK / 'deps', prefix, abi=abi, ndk=ndk, packaged=True)
    deps.common()
    compile_host_dependencies(deps)
    configure(ROOT / 'engine/client/android', WORK / 'decoder', [*deps.cmake_args,
        '-DANDROID_STL=c++_shared', f'-DOREACH_OPUS_SOURCE={deps.work}/opus-source'], deps.env)
    compile_target(WORK / 'decoder', 'oreach_android_media', deps.env)
    shutil.copy2(WORK / 'decoder/liboreach_android_media.so', OUTPUT)
    target = {'arm64-v8a': 'aarch64-linux-android', 'x86_64': 'x86_64-linux-android'}[abi]
    runtime = ndk / 'toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib' / target / 'libc++_shared.so'
    shutil.copy2(runtime, OUTPUT)
    configure(ROOT / 'scripts/media/android', WORK / 'protocol', [*deps.cmake_args,
        f'-DOREACH_MEDIA_SOURCES={SOURCES}/prepared/protocol', f'-DOPENSSL_ROOT_DIR={prefix}'], deps.env)
    compile_target(WORK / 'protocol', 'oreach_media_client', deps.env)
    android_base = SOURCES / 'prepared/sunshine-android-base'
    android_source = WORK / 'prepared/sunshine-android'
    stage_android_host(android_base, android_source)
    options = [*deps.cmake_args, '-DANDROID_STL=c++_shared',
        f'-DOREACH_SUNSHINE_SOURCE_DIR={android_source}', f'-DOREACH_PREPARED_ANDROID_SUNSHINE={android_source}',
        f'-DOREACH_SUNSHINE_COMMON_C_DIR={UPSTREAM}/sunshine-common-c', f'-DOREACH_NANORS_DIR={UPSTREAM}/nanors-a9b1636f9c',
        f'-DOREACH_SIMPLE_WEB_SERVER_DIR={UPSTREAM}/simple-web-server', f'-DOREACH_SUNSHINE_ENET_INCLUDE_DIR={prefix}/include',
        f'-DOREACH_SUNSHINE_ENET_LIBRARY={prefix}/lib/libenet.a', f'-DOREACH_FFMPEG_INCLUDE_DIR={prefix}/include',
        f'-DOPUS_INCLUDE_DIR={prefix}/include', f'-DOPUS_LIBRARY={prefix}/lib/libopus.a',
        f'-DOPENSSL_ROOT_DIR={prefix}', '-DCURL_USE_STATIC_LIBS=TRUE']
    configure(ROOT / 'engine/host/android', WORK / 'host', options, deps.env)
    compile_target(WORK / 'host', 'oreach_android_host', deps.env)
    shutil.copy2(WORK / 'protocol/liboreach_media_client.so', OUTPUT)
    shutil.copy2(WORK / 'host/liboreach_android_host.so', OUTPUT)

def stage_android_host(source, output):
    if output.exists():
        raise ValueError('Android Sunshine stage output must be new')
    subprocess.run([sys.executable, '-B', ROOT / 'engine/host/android/stage_upstream.py',
                    '--source', str(source), '--output', str(output),
                    '--patches', str(ROOT / 'third_party/media/patches/sunshine-android')], check=True)


def apply_windows_host(source):
    host = ROOT / 'engine/host'
    subprocess.run(['patch', '--batch', '--forward', '--fuzz=0', '-p1', '-i',
                    str(host / 'session-certificate.patch')], cwd=source, check=True)
    for header in ('video_protection.h', 'video_fec_blocks.h', 'video_fec_rate.h'):
        shutil.copy2(host / header, source / 'src' / header)
    shutil.copy2(ROOT / 'engine/video_fec_feedback.h', source / 'src/video_fec_feedback.h')
    patches = (host / 'video-protection.patch',
               ROOT / 'engine/host/windows/upstream/0002-session-display-switch.patch',
               ROOT / 'engine/host/windows/upstream/0003-local-cursor.patch',
               host / 'video-feedback.patch')
    for patch in patches:
        subprocess.run(['patch', '--batch', '--forward', '--fuzz=0', '-p1', '-i', str(patch)],
                       cwd=source, check=True)


def windows():
    lock = json.loads((ROOT / 'third_party/media/upstreams.lock.json').read_text(encoding='utf-8'))
    sunshine = UPSTREAM / 'sunshine'
    # The beta source asset already contains the 0001 ledger integration; add only this release's remaining host patches.
    ledger = sunshine / 'src/oreach_stream_change.cpp'
    old = 'budget > 20000 || std::find(rates.begin(), rates.end(), fps)'
    text = ledger.read_text(encoding='utf-8')
    ledger.write_text(text.replace(old, old.replace('20000', '500000')), encoding='utf-8', newline='\n')
    apply_windows_host(sunshine)
    prepare_cpm(lock, UPSTREAM, WORK)
    ffmpeg = WORK / 'ffmpeg-dependencies'
    ffmpeg.mkdir()
    archive = WORK / 'ffmpeg.tar.gz'
    subprocess.run(['curl', '--fail', '--location', '--retry', '3', '-o', str(archive), lock['windows']['ffmpeg']['url']], check=True)
    print('FFmpeg bytes', archive.stat().st_size, flush=True)
    subprocess.run(['tar', '-xf', str(archive), '-C', str(ffmpeg)], check=True)
    source_revision = next(p['revision'] for p in lock['packages'] if p['id'] == 'sunshine')
    native_env = dict(os.environ, BRANCH='control2', BUILD_VERSION='2026.1129.0', COMMIT=source_revision)
    npm = Path(shutil.which('npm.cmd')).as_posix()
    options = ['-DCMAKE_BUILD_TYPE=Release', '-DSUNSHINE_ASSETS_DIR=assets', '-DBUILD_DOCS=OFF', '-DBUILD_TESTS=OFF',
        '-DBUILD_WERROR=OFF', '-DSUNSHINE_ENABLE_TRAY=OFF', '-DSUNSHINE_USE_STATIC_QT=OFF',
        '-DLIBVIRTUALHID_BUILD_WINDOWS_DRIVER=OFF', '-DLIBVIRTUALHID_BUILD_WINDOWS_BROKER=OFF',
        '-DLIBVIRTUALHID_BUILD_MACOS_BROKER=OFF', '-DLIBVIRTUALHID_BUILD_TOOLS=OFF', '-DLIBVIRTUALHID_INSTALL=OFF',
        '-DLIBVIRTUALHID_ENABLE_PACKAGING=OFF', f'-DNPM={npm}', f'-DFFMPEG_PREPARED_BINARIES={(ffmpeg / "ffmpeg").as_posix()}',
        '-DSUNSHINE_PUBLISHER_NAME=Chenova Oreach', '-DSUNSHINE_PUBLISHER_WEBSITE=https://github.com/chenming0v0/Chenova-Oreach',
        '-DSUNSHINE_PUBLISHER_ISSUE_URL=https://github.com/chenming0v0/Chenova-Oreach/issues',
        '-DCMAKE_DISABLE_FIND_PACKAGE_Git=TRUE', '-DFETCHCONTENT_FULLY_DISCONNECTED=ON']
    configure(sunshine, WORK / 'host', options, native_env)
    compile_target(WORK / 'host', 'sunshine', native_env)
    host_out = OUTPUT / 'sunshine'
    host_out.mkdir()
    program, = (WORK / 'host').rglob('sunshine.exe')
    shutil.copy2(program, host_out)
    collect_runtime(host_out, WORK)
    # Windows oreach_media_client.dll 链接 MSYS2 UCRT64 OpenSSL 版 CURL::libcurl（mingw-w64-ucrt-x86_64-curl，gamestream_http.c 依赖 SSL_CTX_set_cert_verify_callback），并随协议 DLL 带上实际导入的运行依赖。
    wrapper = WORK / 'client-project'
    wrapper.mkdir()
    (wrapper / 'CMakeLists.txt').write_text('cmake_minimum_required(VERSION 3.25)\nproject(oreach_release_client LANGUAGES C CXX)\nset(CMAKE_FIND_PACKAGE_TARGETS_GLOBAL TRUE)\nadd_subdirectory("' + (ROOT / 'engine/media-client').as_posix() + '" protocol)\ntarget_link_libraries(oreach_gamestream PRIVATE CURL::libcurl)\nset_target_properties(oreach_media_client PROPERTIES PREFIX "")\n', encoding='utf-8')
    configure(wrapper, WORK / 'protocol', ['-DCMAKE_BUILD_TYPE=Release', '-DFETCHCONTENT_FULLY_DISCONNECTED=ON',
        '-DOREACH_MEDIA_SOURCES=' + (SOURCES / 'prepared/protocol').as_posix()])
    compile_target(WORK / 'protocol', 'oreach_media_client')
    client_out = OUTPUT / 'client'
    client_out.mkdir()
    dll, = (WORK / 'protocol').rglob('oreach_media_client.dll')
    shutil.copy2(dll, client_out)
    # 解码器与便携包通过同一固定源码的 SDL 和 FFmpeg 运行库交换结构体。
    prefix = WORK / 'decoder-prefix'
    deps = Dependencies(SOURCES, WORK / 'decoder-deps', prefix, packaged=True)
    deps.windows_video()
    decoder_env = dict(os.environ, PKG_CONFIG_PATH=(prefix / 'lib/pkgconfig').as_posix())
    configure(ROOT / 'engine/client/windows', WORK / 'decoder', ['-DCMAKE_BUILD_TYPE=Release',
        f'-DCMAKE_PREFIX_PATH={prefix.as_posix()}'], decoder_env)
    compile_target(WORK / 'decoder', 'oreach_windows_media', decoder_env)
    shutil.copy2(WORK / 'decoder/oreach_windows_media.dll', client_out)
    for library in (prefix / 'bin').glob('*.dll'):
        shutil.copy2(library, client_out)
    collect_runtime(client_out, WORK)

if __name__ == '__main__':
    WORK.mkdir(parents=True, exist_ok=True)
    OUTPUT.mkdir(parents=True, exist_ok=True)
    {'windows': windows, 'android': android}[sys.argv[1]]()
