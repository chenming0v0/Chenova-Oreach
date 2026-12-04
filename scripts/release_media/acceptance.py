# SPDX-License-Identifier: AGPL-3.0-only
"""正式发布须验证真实媒体证据及确切候选字节；构建成功不能代替。"""
from common import match_identity, nonempty, read, safe_path, sha256, verify_tree

MEDIA_CASES = {'windows-windows', 'windows-android', 'android-windows', 'android-android'}
OTHER_CASES = {'android-api24', 'android-api37-16k', 'android-arm64-release-r8',
               'cancel-restart-cleanup', 'tailnet-media-consent', 'virtual-display-signed-device'}


def verify_acceptance(root, candidate, expected):
    verify_tree(root)
    report = read(root / 'acceptance.json')
    match_identity(report, expected)
    if report.get('schema') != 1 or report.get('status') != 'passed' or report.get('candidate') != candidate:
        raise ValueError('验收未通过或没有绑定确切候选run/attempt/资产hash')
    cases = report.get('cases', {})
    if set(cases) != MEDIA_CASES | OTHER_CASES:
        raise ValueError('完整媒体、API24/37、arm64、资源回收或虚拟显示器验收缺失')
    for name, case in cases.items():
        if case.get('status') != 'passed' or not case.get('evidence'):
            raise ValueError('缺少真实验收证据：' + name)
        for relative, digest in case['evidence'].items():
            safe_path(relative)
            if relative in ('acceptance.json', 'SHA256SUMS') or sha256(nonempty(root / relative)) != digest:
                raise ValueError('验收证据hash错误：' + name)
        if name in MEDIA_CASES:
            if (case.get('entry') != 'production-shared-route'
                    or case.get('duration_seconds', 0) < 30 or case.get('frames_presented', 0) <= 0
                    or case.get('audio_captured_frames', 0) <= 0 or case.get('audio_played_frames', 0) <= 0
                    or case.get('os_input_feedback') is not True or case.get('closed_and_released') is not True):
                raise ValueError('实际画面/声音/输入/回收闭环未完成：' + name)
    for name, api, pages in (('android-api24', 24, 4096), ('android-api37-16k', 37, 16384)):
        case = cases[name]
        if case.get('api') != api or case.get('page_size') != pages or case.get('native_load') is not True:
            raise ValueError('Android实际API/页大小/生产库加载证据不符：' + name)
    arm = cases['android-arm64-release-r8']
    if arm.get('abi') != 'arm64-v8a' or arm.get('variant') != 'release' or arm.get('r8') is not True:
        raise ValueError('缺少真正arm64 release R8运行验收')
    device = cases['virtual-display-signed-device']
    if (device.get('signature') != 'trusted-production' or device.get('device_tested') is not True
            or device.get('admin_entry') != 'separate-explicit-elevation'):
        raise ValueError('虚拟显示器签名、设备验收或独立显式管理员入口待完成')
    return report
