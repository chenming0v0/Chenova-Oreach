# SPDX-License-Identifier: AGPL-3.0-only
"""暂存同源码的全部Windows媒体运行库、正式绑定和完整对应来源。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import struct
import subprocess
import sys
sys.path.insert(0, str(Path(__file__).resolve().parent / 'release_media'))
from common import REPO, bindings, copy_unique, dump, file_map, identity, nonempty, preview
from materials import collect_rust
from windows import stage, write_release_identity


def verify_pe(path, machine=0x8664):
    with path.open('rb') as stream:
        if stream.read(2) != b'MZ':
            raise ValueError('不是PE：' + str(path))
        stream.seek(0x3C)
        offset = struct.unpack('<I', stream.read(4))[0]
        stream.seek(offset)
        if stream.read(4) != b'PE\0\0' or struct.unpack('<H', stream.read(2))[0] != machine:
            raise ValueError('PE架构不匹配：' + str(path))


def stage_virtual_display(source, target):
    manifest_root = REPO / 'virtual-display'
    package = json.loads((manifest_root / 'source-manifest.json').read_text('utf-8'))['package']
    if not package['production_installable'] and not preview():
        raise ValueError('当前虚拟显示驱动授权只允许预览验证，禁止放进正式发行包')
    helper = nonempty(source / 'oreach-vdd.exe')
    verify_pe(helper)
    driver = source / 'official-driver'
    for name, expected in package['files'].items():
        if hashlib.sha256(nonempty(driver / name).read_bytes()).hexdigest() != expected:
            raise ValueError('虚拟显示驱动不匹配固定官方包：' + name)
    powershell = Path(os.environ['SystemRoot']) / 'System32/WindowsPowerShell/v1.0/powershell.exe'
    for file in (helper, driver / 'mttvdd.cat'):
        subprocess.run([str(powershell), '-NoProfile', '-NonInteractive', '-Command',
                        "if ((Get-AuthenticodeSignature -LiteralPath $env:OREACH_VDD_VERIFY_FILE).Status -ne 'Valid') { exit 1 }"],
                       env={**os.environ, 'OREACH_VDD_VERIFY_FILE': str(file.resolve())}, check=True)
    copy_unique(helper, target / helper.name)
    for name in package['files']:
        copy_unique(driver / name, target / 'official-driver' / name)
    dump(target / 'asset-hashes.json', {helper.name: hashlib.sha256(helper.read_bytes()).hexdigest()})
    shutil.copytree(manifest_root / 'licenses', target / 'licenses')


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--metadata', type=Path, required=True)
    p.add_argument('--incoming', type=Path, required=True)
    p.add_argument('--work', type=Path, required=True)
    p.add_argument('--tsnet', type=Path, required=True)
    p.add_argument('--official-origin', default='')
    p.add_argument('--virtual-display-assets', type=Path, help='已签名 helper 与固定官方驱动的本地目录')
    p.add_argument('--allow-bootstrap-lock', action='store_true',
                   help='仅同run调试运行包使用：接受本次已验签但尚未审核的首轮expanded lock；正式候选不得传入')
    a = p.parse_args()
    resources = REPO / 'desktopApp/build/generated/appResources'
    dll = REPO / 'engine/target/x86_64-pc-windows-msvc/release/oreach_engine.dll'
    bindings(REPO / 'desktopApp/build/generated/uniffi/kotlin', 'windows')
    stage(a.incoming, a.work, a.tsnet, a.official_origin, a.allow_bootstrap_lock)
    if a.virtual_display_assets:
        stage_virtual_display(a.virtual_display_assets, resources / 'common/media/virtual-display')
    copy_unique(dll, resources / 'windows-x64/native/oreach_engine.dll')
    for path in (resources / 'windows-x64/native').glob('*.dll'):
        verify_pe(path)
    for path in (resources / 'common/media/sunshine').rglob('*'):
        if path.suffix.lower() in ('.exe', '.dll'):
            verify_pe(path)
    rust = resources / 'common/media-compliance/rust'
    collect_rust(a.metadata, rust)
    licenses = resources / 'common/licenses'
    shutil.copytree(rust / 'licenses/rust', licenses / 'rust')
    copy_unique(rust / 'rust-dependencies.json', licenses / 'rust-dependencies.json')
    copy_unique(REPO / 'LICENSE', licenses / 'AGPL-3.0.txt')
    copy_unique(REPO / 'desktopApp/distribution/NOTICE.txt', resources / 'common/NOTICE.txt')
    copy_unique(REPO / 'NOTICE.media.md', resources / 'common/NOTICE.media.md')
    copy_unique(rust / 'rust-sources.zip', REPO / 'dist/Chenova-Oreach-v0.1.0-control2.1-native-sources.zip')
    copy_unique(REPO / 'engine/Cargo.lock', REPO / 'dist/Cargo.lock')
    copy_unique(REPO / 'dist/Chenova-Oreach-v0.1.0-control2.1-source.zip', resources / 'common/media-compliance/oreach-source.zip')
    write_release_identity(resources)
    if not preview():
        # 对应源码移出运行镜像，随发行目录按完整集合交付；预览包不发布对应源码。
        materials = resources / 'common/media-compliance'
        target = REPO / 'dist/media-compliance'
        shutil.copytree(materials, target, dirs_exist_ok=True)
        dump(target / 'COMPLIANCE.json', dict(schema=1, **identity(), files=file_map(materials)))
    print('已暂存实际引擎、Sunshine、客户端/解码音频、tsnet、许可与完整对应源码。')


if __name__ == '__main__':
    main()
