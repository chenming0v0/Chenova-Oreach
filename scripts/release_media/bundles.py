# SPDX-License-Identifier: AGPL-3.0-only
"""消费既有media producer布局，严格检查完整对应源码和可重放锁。"""
from pathlib import Path
from common import match_identity, nonempty, preview, producer_identity, read, sha256, unzip, verify_tree
from materials import copy_media_materials


def unpack(incoming, prefix, filename, output, expected, stage):
    unzip(nonempty(incoming / prefix / filename), output)
    verify_tree(output, legacy=True)
    info = read(output / 'BUILD-INFO.json')
    match_identity(info, expected)
    if info.get('status') != 'built' or info.get('stage') != stage:
        raise ValueError('原生组件尚未完成对应构建：' + stage)
    return info


def expected_producer(incoming):
    record = read(incoming / 'producer.json')
    expected = producer_identity(record)
    match_identity(record, expected)
    return expected


def locked_windows(bundle, allow_bootstrap=False):
    info = read(bundle / 'BUILD-INFO.json')
    lock = read(bundle / 'windows-expanded-lock.json')
    mode = lock.get('mode')
    locked = info.get('dependency_lock_mode') == 'locked' and mode == 'locked'
    bootstrap = info.get('dependency_lock_mode') == mode == 'bootstrap-review-required'
    # 同run调试运行包可用本次已验签的首轮快照；预览包可用未审核的bootstrap快照，状态记为preview，不能晋级。
    if not lock.get('packages') or not (locked or preview() or (allow_bootstrap and bootstrap)):
        raise ValueError('Windows正式候选只接受已审核expanded lock重放；bootstrap不能发布')


def windows(incoming, output, materials, allow_bootstrap=False):
    expected = expected_producer(incoming)
    clients, host = output / 'clients', output / 'host'
    unpack(incoming, 'media-native-clients', 'media-release-clients-complete.zip', clients, expected, 'windows-native-clients')
    unpack(incoming, 'media-windows-sunshine', 'media-release-windows-complete.zip', host, expected, 'windows-sunshine')
    for bundle, name in ((clients, 'clients'), (host, 'sunshine')):
        locked_windows(bundle, allow_bootstrap)
        copy_media_materials(bundle, name, expected, materials, allow_bootstrap)
    sunshine = output / 'sunshine'
    unzip(host / 'sunshine-windows-x64-portable.zip', sunshine)
    verify_tree(sunshine, legacy=True)
    match_identity(read(sunshine / 'BUILD-INFO.json'), expected)
    if read(sunshine / 'BUILD-INFO.json').get('sal_audit', {}).get('sal_units') != []:
        raise ValueError('Sunshine SAL排除审计未通过')
    return clients, sunshine, expected


def android(incoming, output, materials, abi):
    expected = expected_producer(incoming)
    info = unpack(incoming, 'media-ndk-' + abi, f'media-release-{abi}-complete.zip', output, expected, 'android-dependencies')
    if any(info.get(k) != v for k, v in dict(abi=abi, api=24, ndk='28.2.13676358', platform_host='built', platform_client='built').items()):
        raise ValueError('NDK ABI/API/工具链或host/client状态不符')
    copy_media_materials(output, 'android-' + abi, expected, materials)
    return expected
