# SPDX-License-Identifier: AGPL-3.0-only
"""验证正式APK确实包含生产媒体库与instrumentation资源，审核每个ELF。"""
import argparse
from pathlib import Path
import zipfile
from android_dependencies import audit_elf
from native_dependencies import require_cloud
from source_lock import dump


def check(app, tests, ndk, output):
    require_cloud()
    output.mkdir(parents=True, exist_ok=True)
    records = []
    with zipfile.ZipFile(app) as archive:
        application_libraries = {Path(name).name for name in archive.namelist() if name.startswith('lib/x86_64/') and name.endswith('.so')}
    for kind, path, required in (
        ('app', app, {'lib/x86_64/' + name for name in (
            'liboreach_engine.so', 'liboreach_android_host.so', 'liboreach_media_client.so',
            'liboreach_android_media.so', 'liboreach_tsnet.so', 'liboreach_app_registry.so', 'libc++_shared.so')}),
        ('tests', tests, {'lib/x86_64/liboreach_android_media_test.so',
                          'assets/android-media/video.au', 'assets/android-media/audio.opus'})):
        with zipfile.ZipFile(path) as archive:
            names = archive.namelist()
            if len(names) != len(set(names)) or not required <= set(names):
                raise ValueError(f'{kind}缺少正式源集/媒体输入或有重复项：{required - set(names)}')
            for name in names:
                if not name.startswith('lib/') or not name.endswith('.so'):
                    continue
                if name.split('/')[1] != 'x86_64':
                    raise ValueError('x86_64测试APK混入其他ABI：' + name)
                target = output / kind / Path(name).name
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(archive.read(name))
                audit_elf(target, ndk / 'toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf',
                          output / kind / (target.name + '-audit'), shared_runtime=True,
                          bundled=application_libraries)
            records.append({'kind': kind, 'apk': str(path), 'required_entries': sorted(required), 'status': 'passed'})
    dump(output / 'result.json', records)


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    for name in ('app', 'tests', 'ndk', 'output'):
        p.add_argument('--' + name, type=Path, required=True)
    a = p.parse_args()
    check(a.app, a.tests, a.ndk, a.output)
