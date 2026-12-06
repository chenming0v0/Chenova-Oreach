# SPDX-License-Identifier: AGPL-3.0-only
"""为配套的 Beta 客户端装配平台文件和可追溯的版本记录。"""
import json
import os
from pathlib import Path, PurePosixPath
import shutil
import sys
from zipfile import ZipFile, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[2]
BUILD = ROOT / 'build'
VERSION = '0.2.0-control2.1-beta.3.11'
BASE_PRODUCT = 'ChenovaOreachControl2'
PRODUCT = 'ChenovaOreachControl'
PREFIX = f'Chenova-Oreach-v{VERSION}'
NATIVE = BUILD / 'beta-platform'

def record():
    return {'version': VERSION, 'source': os.environ['GITHUB_SHA'], 'workflow_run': os.environ['GITHUB_RUN_ID'],
            'source_run': '47510159380', 'source_artifact': '15928357278'}

def dump(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')

def android():
    destination = ROOT / 'androidApp/build/generated/jniLibs/arm64-v8a'
    destination.mkdir(parents=True, exist_ok=True)
    assets = BUILD / 'release-media/android-assets-package'
    assets.mkdir(parents=True, exist_ok=True)
    rebuilt = ['liboreach_android_media.so', 'liboreach_media_client.so', 'liboreach_android_host.so', 'liboreach_tsnet.so']
    for name in [*rebuilt, 'libc++_shared.so']:
        shutil.copy2(NATIVE / name, destination / name)
    build = {**record(), 'abi': 'arm64-v8a', 'rebuilt': [*rebuilt, 'liboreach_engine.so', 'liboreach_app_registry.so'],
             'ndk': '28.2.13676358', 'go': '1.27.4'}
    dump(assets / 'diagnostic-build.json', build)
    dump(assets / 'release-media.json', build)

def windows(archive):
    image = BUILD / 'beta-image' / PRODUCT
    with ZipFile(archive) as z:
        for member in z.infolist():
            path = PurePosixPath(member.filename)
            if path.parts[:1] != (BASE_PRODUCT,) or '..' in path.parts: raise ValueError(member.filename)
        z.extractall(image.parent)
    image.with_name(BASE_PRODUCT).rename(image)
    (image / (BASE_PRODUCT + '.exe')).rename(image / (PRODUCT + '.exe'))
    (image / 'app' / (BASE_PRODUCT + '.cfg')).rename(image / 'app' / (PRODUCT + '.cfg'))
    app = image / 'app'
    resources = app / 'resources'
    cfg = app / (PRODUCT + '.cfg')
    text = cfg.read_text(encoding='utf-8-sig')
    for prefix, libs in [('app-desktop', ROOT / 'app/build/libs'), ('desktopApp', ROOT / 'desktopApp/build/libs')]:
        previous, = app.glob(prefix + '-*.jar')
        current, = [item for item in libs.glob(prefix + '-*.jar') if not item.name.endswith(('-sources.jar','-javadoc.jar','-tests.jar'))]
        deployed = f'{prefix}-{VERSION}.jar'
        if text.count(previous.name) != 1: raise ValueError('启动器的 JAR 路径不唯一：'+previous.name)
        text = text.replace(previous.name, deployed)
        previous.unlink()
        shutil.copy2(current, app / deployed)
    cfg.write_text(text, encoding='utf-8')
    rust = ROOT / 'engine/target/x86_64-pc-windows-msvc/release/oreach_engine.dll'
    shutil.copy2(rust, resources / 'native/oreach_engine.dll')
    shutil.copytree(NATIVE / 'client', resources / 'native', dirs_exist_ok=True)
    tunnel = ROOT / 'engine/native/tsnet'
    shutil.copy2(tunnel / 'dist/oreach_tsnet.dll', resources / 'native/oreach_tsnet.dll')
    shutil.copytree(tunnel / 'licenses', resources / 'licenses/tsnet', dirs_exist_ok=True)
    shutil.copy2(tunnel / 'NOTICE.md', resources / 'licenses/tsnet/NOTICE.md')
    sunshine = resources / 'media/sunshine'
    shutil.copytree(NATIVE / 'sunshine', sunshine, dirs_exist_ok=True)
    dump(sunshine / 'oreach-host-build.json', {'revision':'738edb646494753fed1a4e4155389ae8e6e11fba',
         'integration':3, 'session_certificate':True, 'display_switch':True, 'display_native_modes':True, 'live_bitrate':True, 'sunshine_bytes':(sunshine/'sunshine.exe').stat().st_size})
    build = {**record(), 'baseline_release':'v0.2.0-control2.1-beta.3.10', 'go':'1.27.4',
             'rebuilt':['shared UI','desktop application','oreach_engine.dll','oreach_media_client.dll','oreach_windows_media.dll','oreach_tsnet.dll','sunshine.exe'],
             'reused':['launcher','JVM','Sunshine web assets']}
    dump(image / 'diagnostic-build.json', build)
    dump(resources / 'release-media.json', build)
    shutil.copy2(ROOT / 'scripts/export-windows-diagnostics.ps1', image / 'export-diagnostics.ps1')
    (image / 'DIAGNOSTICS-README.txt').write_text('辰夕易达 Beta 3.11\n解压到新目录并启动 ChenovaOreachControl.exe。\n同账号从设备列表直接连接。协助他人时输入对方登录账号和当前设备验证码。实时调节码率需要控制端和被控端都升级到本版。\n发生断线时可运行 Export-Diagnostics.cmd 导出电脑日志。\n', encoding='utf-8-sig')
    dist = ROOT / 'dist'; dist.mkdir(exist_ok=True)
    with ZipFile(dist / (PREFIX+'-windows-x64-portable.zip'), 'w', ZIP_DEFLATED, compresslevel=4) as out:
        for item in sorted(image.rglob('*')):
            if item.is_file(): out.write(item, item.relative_to(image.parent).as_posix())

if __name__ == '__main__':
    if sys.argv[1] == 'android':
        android()
    elif sys.argv[1] == 'windows':
        windows(Path(sys.argv[2]))
    else:
        raise SystemExit('请选择 android 或 windows')
