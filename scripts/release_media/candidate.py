# SPDX-License-Identifier: AGPL-3.0-only
"""记录最终候选资产身份；绝不把构建或回环诊断标为媒体验收。"""
import argparse
from common import REPO, dump, identity, nonempty, seal, sha256, zip_tree


def record(platform, dist, abi=None, *, status='candidate'):
    prefix = 'Chenova-Oreach-v0.1.0-control2.1'
    if platform == 'android':
        name = prefix + ('-android-arm64.apk' if abi == 'arm64-v8a' else '-android-x86_64-debug.apk')
        assets = [name]
        zip_tree(REPO / 'build/release-media/android-assets/media-compliance', dist / (prefix + '-media-sources.zip'))
    else:
        assets = [prefix + '-windows-x64-' + suffix for suffix in ('setup.exe', 'portable.zip')]
    dump(dist / 'release-candidate.json', dict(identity(), schema=1, platform=platform, abi=abi,
        status=status, media_e2e='pending', virtual_display='blocked-signature-device-acceptance',
        assets={name: sha256(nonempty(dist / name)) for name in assets}))


if __name__ == '__main__':
    from pathlib import Path
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('platform', choices=['windows', 'android'])
    p.add_argument('--dist', type=Path, required=True)
    p.add_argument('--abi', choices=['arm64-v8a', 'x86_64'])
    a = p.parse_args()
    record(a.platform, a.dist, a.abi)
    if a.platform == 'android' and a.abi == 'arm64-v8a':
        seal(a.dist)
