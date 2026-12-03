# SPDX-License-Identifier: AGPL-3.0-only
"""诊断包复用固定 Beta3 原生库，单独记录诊断源码和原生来源。"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import zipfile

BASE = '7d23d68254cbd7ff38889c54802400f88fc032a8'
APK_SHA256 = '8c075f81a038471df54b641f57236bb896962b1ae8c1c6e497413692329a78b6'
NATIVE = {'libc++_shared.so', 'liboreach_android_host.so', 'liboreach_android_media.so',
          'liboreach_engine.so', 'liboreach_media_client.so', 'liboreach_tsnet.so'}
ROOT = Path(__file__).resolve().parents[1]


def stage(apk):
    if hashlib.sha256(apk.read_bytes()).hexdigest() != APK_SHA256:
        raise ValueError('Beta3 APK SHA-256 不匹配')
    changed = subprocess.check_output(['git', 'diff', '--name-only', BASE, '--', 'engine', 'third_party'], cwd=ROOT, text=True)
    reusable_changes = [path for path in changed.splitlines() if not path.startswith('engine/native/tsnet/')]
    if reusable_changes:
        raise ValueError('非 tsnet 原生源码已修改，不能复用 Beta3 原生库：' + '\n'.join(reusable_changes))
    native = ROOT / 'androidApp/build/generated/jniLibs/arm64-v8a'
    assets = ROOT / 'build/release-media/android-assets-package'
    native.mkdir(parents=True, exist_ok=True)
    assets.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(apk) as archive:
        for name in NATIVE:
            (native / name).write_bytes(archive.read('lib/arm64-v8a/' + name))
        # 原发行账本保留原始来源，诊断版本另列，避免将旧原生库标成新源码构建。
        for name in archive.namelist():
            if name == 'assets/release-media.json' or name.startswith('assets/media/') and not name.endswith('/'):
                relative = Path(name.removeprefix('assets/'))
                if relative.is_absolute() or '..' in relative.parts:
                    raise ValueError('非法 APK 资产路径')
                target = assets / relative
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(archive.read(name))
    source = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    record = dict(kind='android-diagnostic', source=source, baseline_native_source=BASE,
                  rebuilt_tsnet_source=source, baseline_apk_sha256=APK_SHA256,
                  native_producer='https://github.com/chenming0v0/Chenova-Oreach/actions/runs/47055246480',
                  baseline_release='https://github.com/chenming0v0/MoFo-Remote/releases/tag/v0.1.0-control2.1-beta.3')
    (assets / 'diagnostic-build.json').write_text(json.dumps(record, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(record, indent=2))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', type=Path)
    stage(parser.parse_args().apk)
