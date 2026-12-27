# SPDX-License-Identifier: AGPL-3.0-only
"""Windows正式媒体资源布局，配合现有Compose安装根和原生路径。"""
import re
import shutil
from common import REPO, copy_unique, dump, identity, match_identity, nonempty, read, release_status
from bundles import windows as unpack_windows

REQUIRED_NATIVE = ('oreach_engine.dll', 'oreach_media_client.dll', 'oreach_windows_media.dll', 'oreach_tsnet.dll')
DECODER_PATTERNS = ('avcodec-*.dll', 'avutil-*.dll', 'swresample-*.dll', 'swscale-*.dll', '*opus*.dll', 'SDL2.dll')
# 对应源码不进入运行镜像；正式发行目录必须随附完整集合并与清单逐字节一致。
REQUIRED_SOURCES = ('clients/media-sources.zip', 'clients/media-sbom.spdx.json',
                    'sunshine/media-sources.zip', 'sunshine/media-sbom.spdx.json',
                    'tsnet/go-sources.zip', 'rust/rust-sources.zip', 'oreach-source.zip')


def file_map(root, exclude=()):
    return {p.relative_to(root).as_posix(): p.stat().st_size for p in sorted(root.rglob("*"))
            if p.is_file() and p.relative_to(root).as_posix() not in exclude}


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
    if marker.get('integration') != 3 or marker.get('revision') != '738edb646494753fed1a4e4155389ae8e6e11fba':
        raise ValueError('Sunshine宿主兼容标记不符')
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


def verify_materials(materials):
    # 对应源码不进入运行镜像；必须在发行目录随附完整集合，清单与实体逐一对应。
    files = file_map(materials)
    for name in REQUIRED_SOURCES:
        if name not in files or not (materials / name).stat().st_size:
            raise ValueError('缺少完整对应源码：' + name)
    return files


def write_release_identity(resources):
    # Compose把common和windows-x64合并为同一个resources；记录合并后的相对路径。
    materials = resources / 'common/media-compliance'
    sources = verify_materials(materials)
    records = {}
    for folder in ('common', 'windows-x64'):
        for name, digest in file_map(resources / folder).items():
            # 对应源码不随镜像安装；清单只声明其大小，实体由发行目录交付。
            if folder == 'common' and name.startswith('media-compliance/'):
                continue
            if name in records and records[name] != digest:
                raise ValueError('Compose资源合并冲突：' + name)
            records[name] = digest
    dump(resources / 'common/release-media.json', dict(schema=1, **identity(),
        status=release_status(), media_e2e='pending', virtual_display='blocked-signature-device-acceptance',
        files=records, correspondingSources=sources))


def verify_packaged(resources):
    verify_layout(resources)
    manifest = read(resources / 'release-media.json')
    for name, digest in manifest.get('files', {}).items():
        path = resources / name
        if not path.is_file() or path.stat().st_size != digest:
            raise ValueError('镜像实体与发布清单不符：' + name)
    declared = set(manifest.get('correspondingSources') or ())
    missing = [name for name in REQUIRED_SOURCES if name not in declared]
    if missing:
        raise ValueError('发布清单缺少对应源码声明：' + ', '.join(missing))
    return manifest


def verify_compliance(materials):
    # 正式发行目录随附的对应源码：COMPLIANCE.json必须声明完整集合并与实体逐字节一致。
    record = read(materials / 'COMPLIANCE.json')
    files = file_map(materials, ('COMPLIANCE.json',))
    for name in REQUIRED_SOURCES:
        if name not in files or not (materials / name).stat().st_size:
            raise ValueError('发行目录缺少完整对应源码：' + name)
    if record.get('files') != files:
        raise ValueError('对应源码清单与发行实体不符')
    return files
