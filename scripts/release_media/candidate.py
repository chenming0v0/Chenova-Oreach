# SPDX-License-Identifier: AGPL-3.0-only
"""记录最终候选资产身份；绝不把构建或回环诊断标为媒体验收。"""
import argparse
import hashlib
import json
import zipfile
from common import REPO, copy_unique, dump, identity, normalize_zip_mtimes, nonempty, read, release_status, sha256, zip_tree


def verify_and_zip_sources(ledger, materials, output):
    # APK只声明随附源码；这里核对实际交付的源码归档与声明逐字节一致。
    declared = read(ledger).get('sources') or {}
    normalize_zip_mtimes(materials)
    zip_tree(materials, output)
    with zipfile.ZipFile(output) as archive:
        actual = {entry.filename: hashlib.sha256(archive.read(entry)).hexdigest()
                  for entry in archive.infolist() if not entry.is_dir()}
    if not declared or actual != declared:
        raise ValueError('交付源码归档与APK清单不符')


def record(platform, dist, abi=None, installer=True):
    prefix = 'Chenova-Oreach-v0.1.0-control2.1'
    if platform == 'android':
        name = prefix + ('-android-arm64.apk' if abi == 'arm64-v8a' else '-android-x86_64-debug.apk')
        assets = [name]
        verify_and_zip_sources(REPO / 'build/release-media/android-assets-package/release-media.json',
                               REPO / 'build/release-media/android-assets/media-compliance',
                               dist / (prefix + '-media-sources.zip'))
    else:
        # 预览镜像没有安装器；便携 ZIP 仍是完整可运行镜像。
        assets = [prefix + '-windows-x64-portable.zip']
        if installer:
            assets.insert(0, prefix + '-windows-x64-setup.exe')
    dump(dist / 'release-candidate.json', dict(identity(), schema=1, platform=platform, abi=abi,
        status=release_status(), media_e2e='pending', virtual_display='blocked-signature-device-acceptance',
        assets={name: sha256(nonempty(dist / name)) for name in assets}))


if __name__ == '__main__':
    from pathlib import Path
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('platform', choices=['windows', 'android'])
    p.add_argument('--dist', type=Path, required=True)
    p.add_argument('--abi', choices=['arm64-v8a', 'x86_64'])
    a = p.parse_args()
    record(a.platform, a.dist, a.abi)
