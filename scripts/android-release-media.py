# SPDX-License-Identifier: AGPL-3.0-only
"""装配正式 APK 的原生运行库及对应源码，验证实际包结构。"""
import argparse
from pathlib import Path
import shutil
import sys
import zipfile
sys.path.insert(0, str(Path(__file__).resolve().parent / 'release_media'))
from common import REPO, bindings, copy_unique, dump
from bundles import android
from elf import details
from materials import collect_rust
from native_contract import ANDROID_LIBS, require_exports
from verify_android_apk import verify_apk


def stage(incoming, work, abi):
    materials = REPO / 'build/release-media/android-assets/media-compliance'
    android(incoming, work, materials, abi)
    native = REPO / 'androidApp/build/generated/jniLibs' / abi
    for name in ('liboreach_media_client.so', 'liboreach_android_host.so', 'liboreach_android_media.so', 'libc++_shared.so'):
        copy_unique(work / name, native / name)
    for source, target in (('test-jni', f'androidMediaTestJni/{abi}'), ('test-assets', 'androidMediaTestAssets')):
        shutil.copytree(work / source, REPO / 'androidApp/build/generated' / target, dirs_exist_ok=True)
    copy_unique(incoming / 'producer.json', materials / 'producer.json')


def prepare(tsnet, metadata, abi):
    native = REPO / 'androidApp/build/generated/jniLibs' / abi
    assets = REPO / 'build/release-media/android-assets'
    materials = assets / 'media-compliance'
    copy_unique(tsnet / 'liboreach_tsnet.so', native / 'liboreach_tsnet.so')
    shutil.copytree(tsnet / 'sources', materials / 'tsnet')
    collect_rust(metadata, materials / 'rust')
    copy_unique(REPO / 'LICENSE', materials / 'LICENSE')
    copy_unique(REPO / 'build/release-media/oreach-source.zip', materials / 'oreach-source.zip')
    bindings(REPO / 'androidApp/build/generated/uniffi/kotlin', 'android')


def verify(apk, manifest, abi, debug, output):
    result = verify_apk(apk, manifest, abi, debug)
    with zipfile.ZipFile(apk) as archive:
        names = set(archive.namelist())
        required = {f'lib/{abi}/{name}' for name in ANDROID_LIBS}
        if not required <= names:
            raise ValueError('正式APK缺少媒体/JNI/tsnet运行库：' + str(required - names))
        for name in required:
            lib = Path(name).name
            actual = details(archive.read(name))
            require_exports(lib, actual['exports'])
            if actual['soname'] != lib:
                raise ValueError('最终APK SONAME不符：' + lib)
        for prefix in ('android-' + abi, 'tsnet', 'rust'):
            ending = {'tsnet': 'go-sources.zip', 'rust': 'rust-sources.zip'}.get(prefix, 'media-sources.zip')
            if 'assets/media-compliance/' + prefix + '/' + ending not in names:
                raise ValueError('APK缺少完整对应源码：' + prefix)
    result.update(status='candidate', media_e2e='pending', mandatory_libraries=sorted(required))
    dump(output, result)


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    commands = p.add_subparsers(dest='command', required=True)
    s = commands.add_parser('stage')
    s.add_argument('--incoming', type=Path, required=True)
    s.add_argument('--work', type=Path, required=True)
    q = commands.add_parser('prepare')
    q.add_argument('--tsnet', type=Path, required=True)
    q.add_argument('--metadata', type=Path, required=True)
    v = commands.add_parser('verify')
    v.add_argument('--apk', type=Path, required=True)
    v.add_argument('--manifest', type=Path, required=True)
    v.add_argument('--debug', action='store_true')
    v.add_argument('--output', type=Path, required=True)
    for parser in (s, q, v):
        parser.add_argument('--abi', choices=['arm64-v8a', 'x86_64'], required=True)
    a = p.parse_args()
    if a.command == 'stage':
        stage(a.incoming, a.work, a.abi)
    elif a.command == 'prepare':
        prepare(a.tsnet, a.metadata, a.abi)
    else:
        verify(a.apk, a.manifest, a.abi, a.debug, a.output)
