# SPDX-License-Identifier: AGPL-3.0-only
"""从共享锁的源码构建隔离依赖前缀；Windows/NDK均只在GitHub执行。"""
import argparse
import json
import os
from pathlib import Path
import shutil
import re
import subprocess
from provenance import build_info, require_cloud_windows
from source_lock import DEFAULT_LOCK, dump, load_lock
from windows_sunshine import execute
from msys_tools import bash_path
from windows_native_cache import counters

NDK_VERSION = '28.2.13676358'


def require_cloud():
    if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('COMPUTERNAME', '').lower() == 'hei1491':
        raise RuntimeError('媒体依赖编译只允许真实GitHub云端执行')


class Dependencies:
    def __init__(self, snapshot, work, prefix, lock_path=DEFAULT_LOCK, abi=None, ndk=None, *, packaged=False):
        require_cloud()
        self.lock = json.loads(Path(lock_path).read_text(encoding='utf-8')) if packaged else load_lock(lock_path)
        self.sources = snapshot / ('upstream' if packaged else 'sources')
        self.work, self.prefix = work, prefix
        self.abi, self.ndk = abi, ndk
        if work.exists() or prefix.exists():
            raise ValueError('依赖工作目录和prefix必须是新目录')
        work.mkdir(parents=True); prefix.mkdir(parents=True)
        self.logs = work / 'logs'; self.logs.mkdir()
        self.env = dict(os.environ)
        self.env['PKG_CONFIG_PATH'] = str(prefix / 'lib/pkgconfig')
        self.env['PKG_CONFIG_LIBDIR'] = str(prefix / 'lib/pkgconfig')
        self.cmake_args = ['-DCMAKE_BUILD_TYPE=Release', '-DCMAKE_POSITION_INDEPENDENT_CODE=ON',
                           '-DCMAKE_INSTALL_LIBDIR=lib', '-DFETCHCONTENT_FULLY_DISCONNECTED=ON',
                           '-DCMAKE_PREFIX_PATH=' + prefix.as_posix(), '-DCMAKE_INSTALL_PREFIX=' + prefix.as_posix()]
        self.commands = []
        self.pc_changes = []
        if abi:
            if os.environ.get('RUNNER_OS') != 'Linux' or not ndk:
                raise ValueError('NDK依赖要求GitHub Linux与明确NDK目录')
            properties = (ndk / 'source.properties').read_text()
            if f'Pkg.Revision = {NDK_VERSION}' not in properties:
                raise ValueError('NDK版本必须为' + NDK_VERSION)
            toolbin = ndk / 'toolchains/llvm/prebuilt/linux-x86_64/bin'
            self.env.update(ANDROID_NDK_ROOT=str(ndk), PATH=str(toolbin) + os.pathsep + self.env['PATH'])
            self.cmake_args += ['-DCMAKE_TOOLCHAIN_FILE=' + (ndk / 'build/cmake/android.toolchain.cmake').as_posix(),
                                '-DANDROID_ABI=' + abi, '-DANDROID_PLATFORM=24', '-DANDROID_STL=c++_static',
                                '-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON', '-DCMAKE_FIND_ROOT_PATH=' + prefix.as_posix()]
        else:
            require_cloud_windows()

    def run(self, command, name, cwd=None):
        if not self.abi and command[0] == 'bash':
            command = [str(bash_path()), *command[1:]]
        self.commands.append({'command': [str(c) for c in command], 'cwd': str(cwd or self.work)})
        dump(self.logs / 'commands.json', self.commands)
        env = self.env
        cached = not self.abi and env.get('OREACH_NATIVE_CCACHE')
        if cached and name.startswith(('openssl-', 'x264-', 'ffmpeg-')):
            env = dict(env, CC='ccache gcc', CXX='ccache g++')
        measure = cached and name.endswith('-build')
        if measure:
            before = counters()
        execute(command, self.logs / (name + '.log'), cwd=cwd or self.work, env=env)
        if measure:
            print('Native cache', name, {key: value - before[key] for key, value in counters().items()}, flush=True)

    def cmake(self, name, source, options):
        build = self.work / name
        self.run(['cmake', '-S', source, '-B', build, '-G', 'Ninja', *self.cmake_args, *options], name + '-configure')
        self.run(['cmake', '--build', build, '--parallel', '2'], name + '-build')
        self.run(['cmake', '--install', build], name + '-install')
        self.relocate_pkgconfig()
        shutil.copy2(build / 'CMakeCache.txt', self.logs / (name + '-CMakeCache.txt'))

    def relocate_pkgconfig(self):
        # 同一个prefix供MSYS shell、原生CMake及下载后的NDK owner使用。
        # 使用pcfiledir消除/d/...与D:/...路径差异及CI工作目录依赖。
        original_prefix = self.shell_path(self.prefix)
        for path in (self.prefix / 'lib/pkgconfig').glob('*.pc'):
            text = path.read_text(encoding='utf-8')
            changed = text.replace(original_prefix + '/', '${prefix}/').replace(self.prefix.as_posix() + '/', '${prefix}/')
            changed = re.sub(r'^prefix=.*$', 'prefix=${pcfiledir}/../..', changed, flags=re.M)
            if changed != text:
                before = path.stat().st_size
                path.write_text(changed, encoding='utf-8', newline='\n')
                self.pc_changes.append({'file': path.name, 'before_bytes': before, 'after_bytes': path.stat().st_size})
        dump(self.logs / 'pkgconfig-relocation.json', self.pc_changes)

    def shell_path(self, path):
        if self.abi:
            return str(path)
        return subprocess.check_output(['cygpath', '-u', str(path)], text=True).strip()

    def openssl(self):
        source = self.work / 'openssl-source'
        shutil.copytree(self.sources / 'openssl', source)
        target = {'arm64-v8a': 'android-arm64', 'x86_64': 'android-x86_64'}.get(self.abi, 'mingw64')
        args = ['perl', 'Configure', target, 'no-shared', 'no-tests', 'no-apps', 'no-docs', 'no-module',
                'no-engine', 'no-zlib', '--libdir=lib', '--prefix=' + self.shell_path(self.prefix)]
        if self.abi:
            args += ['-D__ANDROID_API__=24', '-fPIC']
        self.run(args, 'openssl-configure', source)
        self.run(['make', '-j2'], 'openssl-build', source)
        self.run(['make', 'install_sw'], 'openssl-install', source)
        self.relocate_pkgconfig()

    def common(self):
        self.openssl()
        self.cmake('expat', self.sources / 'expat/expat', ['-DEXPAT_SHARED_LIBS=OFF', '-DEXPAT_BUILD_TESTS=OFF',
                   '-DEXPAT_BUILD_EXAMPLES=OFF', '-DEXPAT_BUILD_TOOLS=OFF', '-DEXPAT_BUILD_DOCS=OFF'])
        self.cmake('curl', self.sources / 'curl', ['-DBUILD_SHARED_LIBS=OFF', '-DBUILD_STATIC_LIBS=ON',
                   '-DBUILD_CURL_EXE=OFF', '-DBUILD_TESTING=OFF', '-DBUILD_LIBCURL_DOCS=OFF', '-DBUILD_MISC_DOCS=OFF',
                   '-DCURL_USE_OPENSSL=ON', '-DCURL_USE_SCHANNEL=OFF', '-DCURL_USE_LIBPSL=OFF',
                   '-DCURL_USE_LIBSSH2=OFF', '-DCURL_USE_LIBSSH=OFF', '-DCURL_USE_GSSAPI=OFF',
                   '-DCURL_ZLIB=OFF', '-DCURL_BROTLI=OFF', '-DCURL_ZSTD=OFF', '-DUSE_NGHTTP2=OFF',
                   '-DUSE_LIBIDN2=OFF', '-DHTTP_ONLY=ON', '-DCURL_USE_PKGCONFIG=OFF',
                   '-DOPENSSL_USE_STATIC_LIBS=TRUE', '-DOPENSSL_ROOT_DIR=' + self.prefix.as_posix()])
        opus = self.work / 'opus-source'
        shutil.copytree(self.sources / 'opus', opus)
        package_version = opus / 'package_version'
        if not package_version.is_file():
            # 固定tarball不带.git和package_version，CMake会把版本算成0；补入锁定的发布版本。
            package_version.write_text('PACKAGE_VERSION="1.6.1"\n', encoding='ascii', newline='\n')
        self.cmake('opus', opus, ['-DBUILD_SHARED_LIBS=' + ('OFF' if self.abi else 'ON'),
                   '-DOPUS_BUILD_TESTING=OFF', '-DOPUS_BUILD_PROGRAMS=OFF', '-DOPUS_INSTALL_PKG_CONFIG_MODULE=ON'])

    def windows_video(self):
        self.cmake('sdl2', self.sources / 'sdl2', ['-DSDL_SHARED=ON', '-DSDL_STATIC=OFF', '-DSDL_TEST=OFF',
                   '-DSDL_TESTS=OFF', '-DSDL_INSTALL_TESTS=OFF'])
        x264 = self.work / 'x264-source'
        shutil.copytree(self.sources / 'x264-b35605ace3', x264)
        self.run(['bash', './configure', '--enable-static', '--enable-pic', '--disable-cli', '--disable-asm',
                  '--prefix=' + self.shell_path(self.prefix)], 'x264-configure', x264)
        self.run(['make', '-j2'], 'x264-build', x264)
        self.run(['make', 'install'], 'x264-install', x264)
        self.relocate_pkgconfig()
        shutil.copy2(x264 / 'config.mak', self.logs / 'x264-config.mak')
        ffmpeg = self.work / 'ffmpeg-source'
        shutil.copytree(self.sources / 'ffmpeg-946fcce07b', ffmpeg)
        self.run(['bash', './configure', '--prefix=' + self.shell_path(self.prefix), '--target-os=mingw32',
                  *(['--cc=ccache gcc', '--cxx=ccache g++'] if self.env.get('OREACH_NATIVE_CCACHE') else []),
                  '--arch=x86_64', '--disable-autodetect', '--disable-everything', '--disable-doc', '--disable-debug',
                  '--disable-x86asm', '--enable-shared', '--disable-static', '--enable-gpl', '--enable-libx264',
                  '--enable-ffmpeg', '--enable-ffprobe', '--enable-avcodec', '--enable-avformat', '--enable-avfilter',
                  '--enable-avdevice', '--enable-swscale', '--enable-swresample', '--enable-decoder=h264,hevc,av1,pcm_s16le,wrapped_avframe',
                  '--enable-parser=h264,hevc,av1', '--enable-demuxer=h264,hevc,obu,wav', '--enable-muxer=h264,wav,null',
                  '--enable-protocol=file,pipe', '--enable-indev=lavfi',
                  '--enable-filter=testsrc2,format,scale,sine,aresample,null,anull,trim,atrim,aformat',
                  # null + wrapped_avframe 将真实硬解帧送到无窗口录证输出，不新增视频压缩编码器。
                  '--enable-encoder=libx264,pcm_s16le,wrapped_avframe',
                  # 月光使用 AV_PIX_FMT_D3D11 的纹理池，FFmpeg 将其注册为 h264_d3d11va2。
                  '--enable-d3d11va', '--enable-dxva2',
                  '--enable-hwaccel=h264_d3d11va,h264_d3d11va2,h264_dxva2,'
                  'hevc_d3d11va,hevc_d3d11va2,hevc_dxva2,av1_d3d11va,av1_d3d11va2,av1_dxva2'],
                 'ffmpeg-configure', ffmpeg)
        self.run(['make', '-j2'], 'ffmpeg-build', ffmpeg)
        self.run(['make', 'install'], 'ffmpeg-install', ffmpeg)
        self.relocate_pkgconfig()
        shutil.copy2(ffmpeg / 'ffbuild/config.mak', self.logs / 'ffmpeg-config.mak')

    def build(self):
        self.common()
        if not self.abi:
            self.windows_video()
        info = build_info(self.lock, 'ndk-dependencies' if self.abi else 'ucrt64-fixed-dependencies')
        info.update(abi=self.abi or 'windows-x64', ndk_version=NDK_VERSION if self.abi else None,
                    status='built', files=[{'path': p.relative_to(self.prefix).as_posix(), 'size': p.stat().st_size}
                                           for p in sorted(self.prefix.rglob('*')) if p.is_file()], commands=self.commands)
        info['components'] = {p['id']: {'revision': p['revision'], 'license': p['license'], 'build_options': p['build_options']}
                              for p in self.lock['packages'] if p['id'] in
                              ['openssl', 'curl', 'expat', 'opus'] + ([] if self.abi else ['sdl2', 'ffmpeg-946fcce07b', 'x264-b35605ace3'])}
        dump(self.prefix / 'BUILD-INFO.json', info)
        return info


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    for name in ['sources', 'work', 'prefix']:
        p.add_argument('--' + name, type=Path, required=True)
    p.add_argument('--abi', choices=['arm64-v8a', 'x86_64'])
    p.add_argument('--ndk', type=Path)
    p.add_argument('--lock', type=Path, default=DEFAULT_LOCK)
    a = p.parse_args()
    Dependencies(a.sources.resolve(), a.work.resolve(), a.prefix.resolve(), a.lock.resolve(),
                 a.abi, a.ndk.resolve() if a.ndk else None).build()
