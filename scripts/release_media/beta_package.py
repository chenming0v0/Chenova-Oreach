# SPDX-License-Identifier: AGPL-3.0-only
"""为配套的 Beta 客户端装配平台文件和可追溯的版本记录。"""
import json
import os
import re
from pathlib import Path, PurePosixPath
import shutil
import subprocess
import sys
from zipfile import ZipFile, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[2]
BUILD = ROOT / 'build'
VERSION = next(line.split('=', 1)[1] for line in (ROOT / 'gradle.properties').read_text().splitlines()
               if line.startswith('oreach.versionName='))
PRODUCT = 'ChenovaOreachControl'
PREFIX = f'Chenova-Oreach-v{VERSION}'
NATIVE = BUILD / 'beta-platform'

# 已发布的固定媒体源码不会随 Actions 临时附件过期。
SOURCE_TAG = 'v0.2.0-control2.1-beta.3.10'
SOURCE_NAME = f'Chenova-Oreach-{SOURCE_TAG}-native-sources.tar.zst'


def sources():
    directory = BUILD / 'beta-inputs'
    directory.mkdir(parents=True, exist_ok=True)
    subprocess.run(['gh', 'release', 'download', SOURCE_TAG, '-R', 'chenming0v0/MoFo-Remote',
                    '-p', SOURCE_NAME, '-O', str(directory / 'media-sources.tar.zst')], check=True)


def record():
    return {'version': VERSION, 'source': os.environ['GITHUB_SHA'], 'workflow_run': os.environ['GITHUB_RUN_ID'],
            'source_release': SOURCE_TAG, 'source_asset': SOURCE_NAME,
            'media_revision': os.environ.get('MEDIA_REVISION'),
            'media_cache_hit': os.environ.get('MEDIA_CACHE_HIT') == 'true'}


def record_media(build, media):
    field = 'reused' if build['media_cache_hit'] else 'rebuilt'
    build.setdefault(field, []).extend(media)


def dump(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')

def android():
    abi = os.environ.get('ANDROID_ABI', 'arm64-v8a')
    destination = ROOT / 'androidApp/build/generated/jniLibs' / abi
    destination.mkdir(parents=True, exist_ok=True)
    assets = BUILD / 'release-media/android-assets-package'
    assets.mkdir(parents=True, exist_ok=True)
    media = ['liboreach_android_media.so', 'liboreach_media_client.so', 'liboreach_android_host.so']
    for name in [*media, 'liboreach_tsnet.so', 'libc++_shared.so']:
        shutil.copy2(NATIVE / name, destination / name)
    build = {**record(), 'abi': abi, 'rebuilt': ['liboreach_tsnet.so', 'liboreach_engine.so', 'liboreach_app_registry.so'],
             'ndk': '28.2.13676358', 'go': '1.27.4'}
    record_media(build, media)
    dump(assets / 'diagnostic-build.json', build)
    dump(assets / 'release-media.json', build)

def windows(archive):
    image = BUILD / 'beta-image' / PRODUCT
    with ZipFile(archive) as z:
        for member in z.infolist():
            path = PurePosixPath(member.filename)
            if path.parts[:1] != (PRODUCT,) or '..' in path.parts: raise ValueError(member.filename)
        z.extractall(image.parent)
    app = image / 'app'
    resources = app / 'resources'
    cfg = app / (PRODUCT + '.cfg')
    text = cfg.read_text(encoding='utf-8-sig')
    text = re.sub(r'(?m)^java-options=-Djpackage.app-version=.*$',
                  'java-options=-Djpackage.app-version=' + VERSION, text)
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
    shutil.copy2(ROOT / 'NOTICE.media.md', resources / 'licenses/NOTICE.media.md')
    gap_licenses = resources / 'licenses/ffmpeg-motion'
    gap_licenses.mkdir(exist_ok=True)
    for name in ('COPYING.LGPLv2.1', 'NOTICE'):
        shutil.copy2(ROOT / 'engine/client/windows/native/gap/ffmpeg-motion' / name, gap_licenses / name)
    sunshine = resources / 'media/sunshine'
    shutil.copytree(NATIVE / 'sunshine', sunshine, dirs_exist_ok=True)
    dump(sunshine / 'oreach-host-build.json', {'revision':'738edb646494753fed1a4e4155389ae8e6e11fba',
         'integration':3, 'session_certificate':True, 'display_switch':True, 'display_native_modes':True, 'live_bitrate':True, 'local_cursor':True, 'adaptive_video_protection':True, 'sunshine_bytes':(sunshine/'sunshine.exe').stat().st_size})
    build = {**record(), 'baseline_release':'v0.2.0-control2.1-beta.3.14', 'go':'1.27.4',
             'rebuilt':['shared UI','desktop application','oreach_engine.dll','oreach_tsnet.dll'],
             'reused':['launcher','JVM','Sunshine web assets']}
    record_media(build, ['oreach_media_client.dll', 'oreach_windows_media.dll', 'sunshine.exe'])
    dump(image / 'diagnostic-build.json', build)
    dump(resources / 'release-media.json', build)
    shutil.copy2(ROOT / 'scripts/export-windows-diagnostics.ps1', image / 'export-diagnostics.ps1')
    (image / 'DIAGNOSTICS-README.txt').write_text(
        f'辰夕易达 {VERSION}\n'
        '解压到新目录并启动 ChenovaOreachControl.exe。\n'
        '同账号设备可从「我的设备」直接连接。协助伙伴时，输入对方的九位设备 ID，点击连接，输入设备验证码，验证通过后选择线路。\n'
        '在设备详情的「画质设置」中可为这台设备单独设置帧率和码率。\n'
        '关闭 Windows 主窗口后程序会继续在后台运行，可从托盘菜单退出。Windows 与 Android 默认开启被控配置保护，可在设置中提前关闭。保护界面保留断开远控入口。\n'
        '请同时更新手机与 Windows 客户端。发生断线时可运行 Export-Diagnostics.cmd 导出电脑日志。\n',
        encoding='utf-8-sig',
    )
    dist = ROOT / 'dist'; dist.mkdir(exist_ok=True)
    with ZipFile(dist / (PREFIX+'-windows-x64-portable.zip'), 'w', ZIP_DEFLATED, compresslevel=4) as out:
        for item in sorted(image.rglob('*')):
            if item.is_file(): out.write(item, item.relative_to(image.parent).as_posix())

def repackage(archive):
    """修正已编译便携包的启动器版本，保留编译来源并记录本次装配来源。"""
    output = ROOT / 'dist' / (PREFIX + '-windows-x64-portable.zip')
    output.parent.mkdir(exist_ok=True)
    if archive.resolve() == output.resolve():
        raise ValueError('输入包与输出包必须使用不同路径')
    with ZipFile(archive) as source, ZipFile(output, 'w', ZIP_DEFLATED, compresslevel=4) as target:
        for entry in source.infolist():
            data = source.read(entry)
            if entry.filename == PRODUCT + '/app/' + PRODUCT + '.cfg':
                text = data.decode('utf-8-sig')
                data = re.sub(r'(?m)^java-options=-Djpackage.app-version=.*$',
                              'java-options=-Djpackage.app-version=' + VERSION, text).encode('utf-8')
            if entry.filename in (PRODUCT + '/diagnostic-build.json', PRODUCT + '/app/resources/release-media.json'):
                record = json.loads(data)
                record['packaging_source'] = os.environ['OREACH_PACKAGING_SOURCE']
                data = (json.dumps(record, ensure_ascii=False, indent=2) + '\n').encode('utf-8')
            target.writestr(entry, data)


if __name__ == '__main__':
    if sys.argv[1] == 'sources':
        sources()
    elif sys.argv[1] == 'android':
        android()
    elif sys.argv[1] == 'windows':
        windows(Path(sys.argv[2]))
    elif sys.argv[1] == 'repackage':
        repackage(Path(sys.argv[2]))
    else:
        raise SystemExit('请选择 sources、android、windows 或 repackage')
