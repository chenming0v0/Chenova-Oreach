# SPDX-License-Identifier: AGPL-3.0-only
"""校验同次NDK完整包后放入现有Android源集，供正式应用编译消费。"""
import argparse
import json
from pathlib import Path
import shutil
from native_dependencies import require_cloud
from prepare_interactive import extract, verify
from source_lock import REPO


def stage(archive, output, abi):
    require_cloud()
    if archive:
        extract(archive, output)
    else:
        verify(output)
    info = json.loads((output / 'BUILD-INFO.json').read_text())
    if info['abi'] != abi or info['platform_host'] != 'built' or info['platform_client'] != 'built':
        raise ValueError('NDK包ABI或真实构建状态不符')
    native = REPO / 'androidApp/build/generated/jniLibs' / abi
    native.mkdir(parents=True, exist_ok=True)
    for name in ('liboreach_media_client.so', 'liboreach_android_host.so', 'liboreach_android_media.so', 'libc++_shared.so'):
        target = native / name
        if target.exists() and target.read_bytes() != (output / name).read_bytes():
            raise ValueError('已有原生库与同次NDK包冲突：' + name)
        shutil.copy2(output / name, target)
    shutil.copytree(output / 'test-jni', REPO / 'androidApp/build/generated/androidMediaTestJni' / abi, dirs_exist_ok=True)
    shutil.copytree(output / 'test-assets', REPO / 'androidApp/build/generated/androidMediaTestAssets', dirs_exist_ok=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--archive', type=Path)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--abi', choices=['arm64-v8a', 'x86_64'], required=True)
    args = parser.parse_args()
    stage(args.archive, args.output.resolve(), args.abi)
