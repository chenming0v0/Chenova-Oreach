# SPDX-License-Identifier: AGPL-3.0-only
"""云端AVD加载同次构建的真实host/protocol DSO，不生成媒体成功证据。"""
import argparse
import os
from pathlib import Path
import subprocess
from native_dependencies import require_cloud
from prepare_interactive import verify
from source_lock import dump
from windows_sunshine import execute


def run(bundle, output):
    require_cloud()
    verify(bundle)
    serial = os.environ['ANDROID_SERIAL']
    adb = ['adb', '-s', serial]
    output.mkdir(parents=True, exist_ok=True)
    remote = '/data/local/tmp/oreach-media-' + os.environ['GITHUB_RUN_ID']
    execute([*adb, 'shell', 'mkdir', '-p', remote], output / 'mkdir.log')
    for name in ('liboreach_android_host.so', 'liboreach_media_client.so', 'libc++_shared.so', 'host-abi-smoke', 'protocol-abi'):
        execute([*adb, 'push', bundle / name, remote + '/' + name], output / ('push-' + name + '.log'))
    execute([*adb, 'shell', 'chmod', '700', remote + '/host-abi-smoke', remote + '/protocol-abi'], output / 'chmod.log')
    execute([*adb, 'shell', 'getprop'], output / 'device-properties.txt')
    execute([*adb, 'shell', 'env', 'LD_LIBRARY_PATH=' + remote,
             remote + '/host-abi-smoke', remote + '/liboreach_android_host.so'], output / 'host-abi.log')
    execute([*adb, 'shell', 'env', 'LD_LIBRARY_PATH=' + remote,
             remote + '/protocol-abi', '--abi'], output / 'protocol-abi.log')
    dump(output / 'abi-result.json', {'status': 'passed', 'host_unprepared_abi': True, 'protocol_abi': True,
                                     'media_projection': 'not-run', 'media_e2e': 'not-run'})


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--bundle', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    run(args.bundle.resolve(), args.output.resolve())
