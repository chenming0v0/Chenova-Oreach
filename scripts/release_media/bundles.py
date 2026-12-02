# SPDX-License-Identifier: AGPL-3.0-only
"""解包原生构建产物，连同该构建的源码与许可一起装配。"""
from common import nonempty, read, unzip
from materials import copy_media_materials


def unpack(incoming, prefix, filename, output, stage):
    unzip(nonempty(incoming / prefix / filename), output)
    info = read(output / 'BUILD-INFO.json')
    if info.get('status') != 'built' or info.get('stage') != stage:
        raise ValueError('原生组件尚未完成对应构建：' + stage)
    return info


def locked_windows(bundle):
    info = read(bundle / 'BUILD-INFO.json')
    lock = read(bundle / 'windows-expanded-lock.json')
    return info.get('dependency_lock_mode') == 'locked' and lock.get('mode') == 'locked' and bool(lock.get('packages'))


def windows(incoming, output, materials, allow_bootstrap=False):
    clients, host = output / 'clients', output / 'host'
    unpack(incoming, 'media-native-clients', 'media-release-clients-complete.zip', clients, 'windows-native-clients')
    unpack(incoming, 'media-windows-sunshine', 'media-release-windows-complete.zip', host, 'windows-sunshine')
    reviewed = locked_windows(clients) and locked_windows(host)
    if not reviewed and not allow_bootstrap:
        raise ValueError('Windows 正式候选需要已审核的 expanded lock；bootstrap 仅用于预览和测试')
    for bundle, name in ((clients, 'clients'), (host, 'sunshine')):
        copy_media_materials(bundle, name, materials)
    sunshine = output / 'sunshine'
    unzip(host / 'sunshine-windows-x64-portable.zip', sunshine)
    if read(sunshine / 'BUILD-INFO.json').get('sal_audit', {}).get('sal_units') != []:
        raise ValueError('Sunshine SAL排除审计未通过')
    return clients, sunshine, reviewed


def android(incoming, output, materials, abi):
    info = unpack(incoming, 'media-ndk-' + abi, f'media-release-{abi}-complete.zip', output, 'android-dependencies')
    if any(info.get(k) != v for k, v in dict(abi=abi, api=24, ndk='28.2.13676358', platform_host='built', platform_client='built').items()):
        raise ValueError('NDK ABI/API/工具链或host/client状态不符')
    copy_media_materials(output, 'android-' + abi, materials)
    return read(incoming / 'producer.json')
