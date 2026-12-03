# SPDX-License-Identifier: AGPL-3.0-only
"""在云端用固定发布包验证真实加载与应用入口；该夹具不用于生成发布候选。"""
import argparse
import ctypes
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import urllib.request
import zipfile

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / 'scripts/release_media'))
from common import dump, require_cloud

ASSET = 'Chenova-Oreach-v0.1.0-control2.1-preview-703962d-windows-x64-portable.zip'
URL = 'https://github.com/chenming0v0/MoFo-Remote/releases/download/v0.1.0-control2.1-beta.1/' + ASSET
SHA256 = '24f94c28462f4be8250a4fac037a46078e7bee227ac9eab140a4e93efd67a843'
RESOURCE_PREFIX = 'ChenovaOreachControl2/app/resources/'


def prepare(work):
    archive = work / ASSET
    urllib.request.urlretrieve(URL, archive)
    if hashlib.sha256(archive.read_bytes()).hexdigest() != SHA256:
        raise ValueError('固定发布包 SHA256 不符')
    resources = REPO / 'desktopApp/build/generated/appResources/common'
    with zipfile.ZipFile(archive) as source:
        for member in source.infolist():
            if not member.filename.startswith(RESOURCE_PREFIX) or member.is_dir():
                continue
            relative = Path(member.filename.removeprefix(RESOURCE_PREFIX))
            if relative.is_absolute() or '..' in relative.parts:
                raise ValueError('资源归档路径无效')
            target = resources / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(source.read(member))
    dump(work / 'fixture.json', dict(url=URL, sha256=SHA256, resources=str(resources)))


def clean_environment():
    env = dict(os.environ)
    env['PATH'] = str(Path(env['SYSTEMROOT']) / 'System32') + ';' + env['SYSTEMROOT']
    for key in ('JAVA_HOME', 'JDK_JAVA_OPTIONS', 'JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS'):
        env.pop(key, None)
    return env


def run(work, name, command, success=True):
    result = subprocess.run(command, cwd=work, env=clean_environment(), capture_output=True,
                            text=True, encoding='utf-8', errors='replace', timeout=180)
    (work / (name + '.log')).write_text(result.stdout + result.stderr, encoding='utf-8')
    if (result.returncode == 0) != success:
        raise ValueError(f'{name} 退出码异常：{result.returncode}\n{result.stdout}\n{result.stderr}')
    return result


def native(work):
    resources = REPO / 'desktopApp/build/generated/appResources/common'
    native_dir = resources / 'native'
    # 在独立进程复现旧加载方式，确保夹具的缺陷没有被 runner 环境掩盖。
    run(work, 'legacy-loader', [sys.executable, str(Path(__file__).resolve()),
        '--work', str(work), 'legacy', '--library', str(native_dir / 'oreach_windows_media.dll')])
    messages = (work / 'native-tests.jsonl').read_text(encoding='utf-8').splitlines()
    found = set()
    for line in messages:
        value = json.loads(line)
        if value.get('reason') != 'compiler-artifact' or value.get('target', {}).get('name') != 'native_loading':
            continue
        executable = value.get('executable')
        if not executable:
            continue
        source = value['target']['src_path'].replace('\\', '/')
        kind = 'windows' if '/windows-client/' in source else 'protocol'
        variable = 'OREACH_WINDOWS_MEDIA_LIBRARY' if kind == 'windows' else 'OREACH_PROTOCOL_LIBRARY'
        library = 'oreach_windows_media.dll' if kind == 'windows' else 'oreach_media_client.dll'
        os.environ[variable] = str(native_dir / library)
        run(work, kind + '-native-loading', [executable, '--nocapture'])
        found.add(kind)
    if found != {'windows', 'protocol'}:
        raise ValueError('缺少两个正式 Rust 加载入口的测试可执行文件')
    dump(work / 'native-result.json', dict(status='passed', loaders=sorted(found), legacy_failure=126))


def launch(work, root, name, error=None):
    output = work / (name + '.json')
    run(work, name, [str(root / 'ChenovaOreachControl2.exe'), '--self-test', '--output', str(output),
        '--data-dir', str(work / ('data-' + name))], success=error is None)
    report = json.loads(output.read_text(encoding='utf-8'))
    if error is not None:
        if report.get('ok') is not False or error not in report.get('error', ''):
            raise ValueError(f'{name} 没有返回预期媒体错误：{report}')
        return
    if report.get('ok') is not True or report.get('mediaPlatformConfigured') is not True:
        raise ValueError(f'{name} 应用媒体初始化未通过：{report}')
    if not report.get('dpapiRoundTrip') or not report.get('identityPersistence'):
        raise ValueError(f'{name} 原有安全存储检查未通过')
    if report['connection']['status'] != 'connected' or not report['probe']['message']:
        raise ValueError(f'{name} 原有回环检查未通过')
    if Path(report['javaHome']).resolve() != (root / 'runtime').resolve():
        raise ValueError('未使用随包运行时')
    if Path(report['nativeLibrary']).resolve() != (root / 'app/resources/native/oreach_engine.dll').resolve():
        raise ValueError('未使用当前镜像引擎')


def application(work):
    root = REPO / 'desktopApp/build/compose/binaries/main/app/ChenovaOreachControl2'
    launch(work, root, 'image-self-test')
    relocated = work / 'Oreach Relocated Ågård (portable)' / 'ChenovaOreachControl2'
    shutil.copytree(root, relocated)
    launch(work, relocated, 'portable-self-test')
    dependency = relocated / 'app/resources/native/SDL2.dll'
    hidden = dependency.with_suffix('.dll.disabled')
    dependency.rename(hidden)
    try:
        launch(work, relocated, 'missing-media-dependency', 'Windows 媒体 DLL 加载失败')
        report = json.loads((work / 'missing-media-dependency.json').read_text(encoding='utf-8'))
        if '126' not in report['error']:
            raise ValueError('缺失依赖没有保留 Windows 错误码')
    finally:
        hidden.rename(dependency)
    launch(work, relocated, 'restored-media-dependency')
    dump(work / 'application-result.json', dict(status='passed', source_sha=os.environ['GITHUB_SHA'],
         cases=['image', 'relocated', 'missing-dependency', 'restored'], media_streaming_tested=False))


if __name__ == '__main__':
    require_cloud()
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--work', type=Path, required=True)
    parser.add_argument('mode', choices=['prepare', 'legacy', 'native', 'application'])
    parser.add_argument('--library', type=Path)
    args = parser.parse_args()
    args.work.mkdir(parents=True, exist_ok=True)
    if args.mode == 'legacy':
        # ctypes 的 DLL 构造器会重写找不到模块的异常；直接保留 Win32 返回码。
        kernel = ctypes.WinDLL('kernel32', use_last_error=True)
        kernel.LoadLibraryExW.argtypes = [ctypes.c_wchar_p, ctypes.c_void_p, ctypes.c_uint32]
        kernel.LoadLibraryExW.restype = ctypes.c_void_p
        kernel.FreeLibrary.argtypes = [ctypes.c_void_p]
        handle = kernel.LoadLibraryExW(str(args.library), None, 0)
        code = ctypes.get_last_error()
        if handle:
            kernel.FreeLibrary(handle)
            raise ValueError('旧加载方式未复现，检查依赖是否被预加载或环境污染')
        if code != 126:
            raise ctypes.WinError(code)
        print('旧加载方式复现 WinError 126：依赖目录没有进入搜索范围')
    else:
        {'prepare': prepare, 'native': native, 'application': application}[args.mode](args.work.resolve())
