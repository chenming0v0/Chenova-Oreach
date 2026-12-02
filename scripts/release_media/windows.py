# SPDX-License-Identifier: AGPL-3.0-only
"""Windows正式媒体资源布局，配合现有Compose安装根和原生路径。"""
import re
import shutil
from common import REPO, copy_unique, dump, file_map, identity, match_identity, nonempty, read, sha256, verify_tree
from bundles import windows as unpack_windows

REQUIRED_NATIVE = ('oreach_engine.dll', 'oreach_media_client.dll', 'oreach_windows_media.dll', 'oreach_tsnet.dll')
DECODER_PATTERNS = ('avcodec-*.dll', 'avutil-*.dll', 'swresample-*.dll', 'swscale-*.dll', '*opus*.dll', 'SDL2.dll')


def reject_drivers(root):
    for path in root.rglob('*'):
        if path.is_file() and (path.suffix.lower() in ('.sys', '.cat', '.inf')
                or any(word in path.name.lower() for word in ('driver-install', 'install-driver', 'devcon', 'nefcon'))):
            raise ValueError('驱动未经独立签名/设备验收，不得混入per-user安装：' + str(path))


def verify_layout(resources):
    native = resources / 'native'
    for name in REQUIRED_NATIVE:
        nonempty(native / name)
    for pattern in DECODER_PATTERNS:
        if not any(p.stat().st_size for p in native.glob(pattern)):
            raise ValueError('缺少实际解码/音频运行库：' + pattern)
    sunshine = resources / 'media/sunshine'
    for name in ('sunshine.exe', 'assets/web/index.html', 'oreach-host-build.json', 'LICENSE.Sunshine', 'zlib1.dll'):
        nonempty(sunshine / name)
    if not any(p.is_file() and p.stat().st_size for p in (sunshine / 'assets/shaders').rglob('*')):
        raise ValueError('缺少Sunshine运行shader')
    marker = read(sunshine / 'oreach-host-build.json')
    if (marker.get('integration') != 3 or marker.get('revision') != '738edb646494753fed1a4e4155389ae8e6e11fba'
            or marker.get('sunshine_sha256') != sha256(sunshine / 'sunshine.exe')):
        raise ValueError('Sunshine实际EXE与受控host标记不一致')
    config = read(resources / 'oreach-platform.json')
    if config.get('schema_version') != 1 or config.get('tailscale', {}).get('enabled') is not True:
        raise ValueError('内嵌tsnet随包配置缺失')
    reject_drivers(resources)


def stage(incoming, work, tsnet, official_origin, allow_bootstrap=False):
    resources = REPO / 'desktopApp/build/generated/appResources'
    materials = resources / 'common/media-compliance'
    clients, sunshine, expected = unpack_windows(incoming, work, materials, allow_bootstrap)
    native = resources / 'windows-x64/native'
    for path in (clients / 'native').glob('*.dll'):
        copy_unique(path, native / path.name)
    verify_tree(tsnet)
    match_identity(read(tsnet / 'BUILD-INFO.json'), identity())
    copy_unique(tsnet / 'oreach_tsnet.dll', native / 'oreach_tsnet.dll')
    shutil.copytree(tsnet / 'sources', materials / 'tsnet')
    shutil.copytree(sunshine, resources / 'common/media/sunshine')
    if official_origin and not re.fullmatch(r'https://[A-Za-z0-9.-]+(?::[0-9]{1,5})?', official_origin):
        raise ValueError('官方origin必须来自构建变量中的HTTPS origin')
    dump(resources / 'common/oreach-platform.json', dict(schema_version=1,
        official_origin=official_origin or None, tailscale=dict(enabled=True, control_url=None)))
    copy_unique(incoming / 'producer.json', materials / 'producer.json')
    return expected


def seal_resources(resources):
    # Compose把common和windows-x64合并为同一个resources；记录合并后的相对路径。
    records = {}
    for folder in ('common', 'windows-x64'):
        for name, digest in file_map(resources / folder).items():
            if name in records and records[name] != digest:
                raise ValueError('Compose资源合并冲突：' + name)
            records[name] = digest
    dump(resources / 'common/release-media.json', dict(schema=1, **identity(),
        status='candidate', media_e2e='pending', virtual_display='blocked-signature-device-acceptance', files=records))


def verify_packaged(resources):
    verify_layout(resources)
    manifest = read(resources / 'release-media.json')
    if file_map(resources, ('release-media.json',)) != manifest['files']:
        raise ValueError('安装后资源实体集合或hash不符')
    # 重定位检查仍使用同一run的最终字节；正式晋级另核对候选run身份。
    for name, digest in manifest['files'].items():
        from common import safe_path
        safe_path(name)
        if sha256(resources / name) != digest:
            raise ValueError('安装后的媒体/许可/源码发生变化：' + name)
    for prefix in ('clients', 'sunshine', 'tsnet'):
        nonempty(resources / 'media-compliance' / prefix / ('go-sources.zip' if prefix == 'tsnet' else 'media-sources.zip'))
    return manifest
