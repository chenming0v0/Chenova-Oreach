# SPDX-License-Identifier: AGPL-3.0-only
"""正式APK的原生装配、来源资产和最终字节校验。"""
import argparse
import array
import math
from pathlib import Path, PurePosixPath
import shutil
import sys
import wave
import zipfile
sys.path.insert(0, str(Path(__file__).resolve().parent / 'release_media'))
from common import REPO, bindings, copy_unique, dump, identity, match_identity, nonempty, read, release_status
from bundles import android
from elf import details
from materials import collect_rust
from native_contract import ANDROID_LIBS, require_exports
from verify_android_apk import verify_apk

# JNA 与 registry 由上游/生成器产出，SONAME 不等于加载名；与暂存阶段的账本保持同一豁免集合。
SONAME_EXEMPT = {'liboreach_app_registry.so', 'libjnidispatch.so'}


def file_map(root, exclude=()):
    return {p.relative_to(root).as_posix(): p.stat().st_size for p in sorted(root.rglob("*"))
            if p.is_file() and p.relative_to(root).as_posix() not in exclude}


def stage(incoming, work, abi):
    materials = REPO / 'build/release-media/android-assets/media-compliance'
    expected = android(incoming, work, materials, abi)
    native = REPO / 'androidApp/build/generated/jniLibs' / abi
    for name in ('liboreach_media_client.so', 'liboreach_android_host.so', 'liboreach_android_media.so', 'libc++_shared.so'):
        copy_unique(work / name, native / name)
    for source, target in (('test-jni', f'androidMediaTestJni/{abi}'), ('test-assets', 'androidMediaTestAssets')):
        shutil.copytree(work / source, REPO / 'androidApp/build/generated' / target, dirs_exist_ok=True)
    copy_unique(incoming / 'producer.json', materials / 'producer.json')
    dump(materials / 'native-producer.json', expected)


def ensure_tone():
    """补齐调试/音量验收要播放的循环音源；producer已带同路径时不覆盖。"""
    target = REPO / 'androidApp/build/generated/androidMediaTestAssets/media/tone.wav'
    if target.is_file():
        return
    rate = 48000
    samples = array.array('h', (max(-32768, min(32767, int(0.04 * 32767 *
        math.sin(2 * math.pi * 440 * index / rate)))) for index in range(rate * 4)))
    target.parent.mkdir(parents=True, exist_ok=True)
    with wave.open(str(target), 'wb') as output:
        output.setnchannels(1); output.setsampwidth(2); output.setframerate(rate)
        output.writeframes(samples.tobytes())


def source_files(materials, abi):
    # 对应源码不进入APK；随同一发行集的 -media-sources.zip 交付，清单与实体逐一对应。
    files = file_map(materials)
    for name in (f'android-{abi}/media-sources.zip', 'tsnet/go-sources.zip', 'rust/rust-sources.zip'):
        if name not in files or not (materials / name).stat().st_size:
            raise ValueError('缺少完整对应源码：' + name)
    return files


def prepare(tsnet, metadata, abi):
    native = REPO / 'androidApp/build/generated/jniLibs' / abi
    assets = REPO / 'build/release-media/android-assets'
    materials = assets / 'media-compliance'
    package = REPO / 'build/release-media/android-assets-package'
    match_identity(read(tsnet / 'BUILD-INFO.json'), identity())
    copy_unique(tsnet / 'liboreach_tsnet.so', native / 'liboreach_tsnet.so')
    shutil.copytree(tsnet / 'sources', materials / 'tsnet')
    collect_rust(metadata, materials / 'rust')
    copy_unique(REPO / 'LICENSE', materials / 'LICENSE')
    copy_unique(REPO / 'build/release-media/oreach-source.zip', materials / 'oreach-source.zip')
    ensure_tone()
    bindings(REPO / 'androidApp/build/generated/uniffi/kotlin', 'android')
    libraries = {}
    for name in sorted(ANDROID_LIBS - SONAME_EXEMPT):
        content = nonempty(native / name).read_bytes()
        record = details(content)
        if record['soname'] != name:
            raise ValueError('原生库SONAME与加载名不一致：' + name)
        require_exports(name, record['exports'])
        libraries[name] = record
    package.mkdir(parents=True, exist_ok=True)
    dump(package / 'release-media.json', dict(schema=1, **identity(), abi=abi, status=release_status(),
        media_e2e='pending', libraries=libraries, files=packaged_files(package),
        sources=source_files(materials, abi)))


def packaged_files(root):
    """aapt 默认忽略点开头的路径等实体；它们仍完整保存在对应源码 zip 中。"""
    def packaged(name):
        parts = PurePosixPath(name).parts
        return not any(part.startswith('.') or part in ('CVS', 'thumbs.db', 'picasa.ini')
                       or part.endswith(('~', '.scc')) for part in parts)
    return {name: digest for name, digest in file_map(root).items() if packaged(name)}


def verify(apk, manifest, abi, debug, output):
    result = verify_apk(apk, manifest, abi, debug)
    with zipfile.ZipFile(apk) as archive:
        names = set(archive.namelist())
        required = {f'lib/{abi}/{name}' for name in ANDROID_LIBS}
        if not required <= names:
            raise ValueError('正式APK缺少媒体/JNI/tsnet运行库：' + str(required - names))
        record = __import__('json').loads(archive.read('assets/release-media.json'))
        match_identity(record, identity())
        if record.get('abi') != abi or set(record['libraries']) != ANDROID_LIBS - SONAME_EXEMPT:
            raise ValueError('最终APK原生材料账本缺项或ABI不符')
        source_assets = {name.removeprefix('assets/') for name in names if name.startswith('assets/media-compliance/') and not name.endswith('/')}
        if source_assets:
            raise ValueError('正式APK不得内嵌对应源码；应与同一发行集的源码归档独立交付')
        if source_assets != set(record['files']):
            raise ValueError('最终APK对应源码/许可实体集合不符；APK缺少：' + str(sorted(set(record['files']) - source_assets)[:8]) +
                             '；APK多出：' + str(sorted(source_assets - set(record['files']))[:8]))
        for name, digest in record['files'].items():
            if archive.getinfo('assets/' + name).file_size != digest:
                raise ValueError('APK来源/许可资产损坏：' + name)
        for name in required:
            lib = Path(name).name
            actual = details(archive.read(name))
            require_exports(lib, actual['exports'])
            if lib not in SONAME_EXEMPT and actual['soname'] != lib:
                raise ValueError('最终APK SONAME不符：' + lib)
        declared = set(record.get('sources') or ())
        missing = [name for name in (f'android-{abi}/media-sources.zip', 'tsnet/go-sources.zip', 'rust/rust-sources.zip')
                   if name not in declared]
        if missing:
            raise ValueError('APK清单未声明随附对应源码：' + ', '.join(missing))
    result.update(status=release_status(), media_e2e='pending', producer=record, mandatory_libraries=sorted(required))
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
