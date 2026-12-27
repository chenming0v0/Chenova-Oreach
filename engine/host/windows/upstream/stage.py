# SPDX-License-Identifier: AGPL-3.0-only
"""只暂存 host 必需运行物；依赖 DLL 必须由构建 owner 的 PE 审计补齐。"""
import argparse
import hashlib
import json
import shutil
from pathlib import Path


def main():
    parser = argparse.ArgumentParser()
    for name in ('source', 'build', 'output'):
        parser.add_argument('--' + name, required=True, type=Path)
    args = parser.parse_args()
    binary = args.build / 'sunshine.exe'
    if not binary.is_file():
        raise SystemExit('缺少 sunshine.exe')
    assets = args.build / 'assets'
    if not assets.is_dir() or not (assets / 'web').is_dir() or not (assets / 'shaders').is_dir():
        raise SystemExit('缺少构建后 assets（含 WebUI）')
    args.output.mkdir(parents=True, exist_ok=True)
    shutil.copy2(binary, args.output / binary.name)
    shutil.copytree(assets, args.output / 'assets', dirs_exist_ok=True)
    shutil.copy2(args.source / 'LICENSE', args.output / 'LICENSE.Sunshine')
    for dll in args.build.glob('*.dll'):
        shutil.copy2(dll, args.output / dll.name)
    metadata = {'revision': '738edb646494753fed1a4e4155389ae8e6e11fba', 'integration': 3, 'session_certificate': True,
                'sunshine_sha256': hashlib.sha256(binary.read_bytes()).hexdigest()}
    (args.output / 'oreach-host-build.json').write_text(json.dumps(metadata, indent=2) + '\n', encoding='utf-8')
    print('Staged controlled Sunshine; PE dependency/license audit remains a packaging gate')


if __name__ == '__main__':
    main()
