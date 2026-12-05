# SPDX-License-Identifier: AGPL-3.0-only
"""从已发布便携包复用平台运行时，替换本次编译的 Rust 引擎并生成诊断发行包。"""
import argparse
import json
import os
from pathlib import Path
import shutil
import zipfile

ROOT = Path(__file__).resolve().parents[1]
PRODUCT = 'ChenovaOreachControl2'
VERSION = '0.2.0-control2.1-beta.3.6'


def prepare(archive: Path, work: Path):
    print(f'Baseline portable bytes: {archive.stat().st_size}', flush=True)
    with zipfile.ZipFile(archive) as z:
        for entry in z.infolist():
            relative = Path(entry.filename)
            if relative.is_absolute() or '..' in relative.parts:
                raise ValueError('非法归档路径')
            z.extract(entry, work)
    images = list(work.rglob(f'{PRODUCT}.exe'))
    if len(images) != 1:
        raise ValueError(f'需要唯一桌面启动器，实际 {len(images)}')
    (work / 'image-path.txt').write_text(str(images[0].parent), encoding='utf-8')


def package(work: Path, engine: Path, output: Path):
    image = Path((work / 'image-path.txt').read_text(encoding='utf-8'))
    destination = image / 'app/resources/native/oreach_engine.dll'
    shutil.copy2(engine, destination)
    record = dict(version=VERSION, source=os.environ.get('GITHUB_SHA', 'development'),
                  baseline_release='v0.2.0-control2.1-beta.3.2', rebuilt=['oreach_engine.dll'],
                  engine_bytes=destination.stat().st_size,
                  diagnostics=r'%LOCALAPPDATA%\Chenova\Oreach-Control2\diagnostics')
    (image / 'diagnostic-build.json').write_text(json.dumps(record, ensure_ascii=False, indent=2)+'\n', encoding='utf-8')
    shutil.copy2(ROOT / 'scripts/export-windows-diagnostics.ps1', image / 'export-diagnostics.ps1')
    (image / 'Export-Diagnostics.cmd').write_bytes(
        b'@echo off\r\npowershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0export-diagnostics.ps1"\r\npause\r\n')
    (image / 'DIAGNOSTICS-README.txt').write_text('''Windows 自动连接修复版 Beta 3.6

1. 解压到新目录，关闭旧版，再启动 ChenovaOreachControl2.exe。
2. 手机继续使用 Beta 3.4。同账号设备直接连接，无需手动配对、PIN 或二次批准。
3. 本版修复重连后约 30 秒被踢出；可连接超过两分钟，再切换帧率并重连。
4. 退出发生后双击 Export-Diagnostics.cmd，生成的 ZIP 会放在桌面。
5. 发送电脑 ZIP、手机完整诊断 ZIP，并注明发生时间。

日志目录：%LOCALAPPDATA%\\Chenova\\Oreach-Control2\\diagnostics
engine.log：媒体首次停止来源、错误阶段、原始错误码。
tailnet.log：保活状态、身份复核与首次会话终止原因。
host.log：宿主输出分类、健康检查来源、退出码和清理先后。
每类保留当前与上一份日志，各约 2 MiB，总计约 12 MiB。
日志使用 unix_ms（Unix 毫秒）和进程号，方便与手机时间对齐。
不保存输入内容、配对 PIN、密钥或请求原文。

若使用 --data-dir 自定义数据目录，请直接打包该目录下的 diagnostics 文件夹。
''', encoding='utf-8-sig')
    output.mkdir(parents=True, exist_ok=True)
    target = output / f'Chenova-Oreach-v{VERSION}-windows-x64-portable.zip'
    with zipfile.ZipFile(target, 'w', zipfile.ZIP_DEFLATED, compresslevel=6) as z:
        for path in sorted(image.rglob('*')):
            if path.is_file():
                z.write(path, f'{PRODUCT}/{path.relative_to(image).as_posix()}')
    print(json.dumps(record, ensure_ascii=False), flush=True)
    print(f'{target.name}: {target.stat().st_size} bytes', flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='command', required=True)
    p = sub.add_parser('prepare')
    p.add_argument('--archive', type=Path, required=True)
    p.add_argument('--work', type=Path, required=True)
    p = sub.add_parser('package')
    p.add_argument('--work', type=Path, required=True)
    p.add_argument('--engine', type=Path, required=True)
    p.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if args.command == 'prepare':
        prepare(args.archive, args.work)
    else:
        package(args.work, args.engine, args.output)
