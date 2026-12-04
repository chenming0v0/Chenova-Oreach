# SPDX-License-Identifier: AGPL-3.0-only
"""云端媒体原生构建入口；应用安装器与根集成由主构建流程负责。"""
import argparse
from pathlib import Path
from source_lock import DEFAULT_LOCK, REPO
from windows_sunshine import build


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--target', choices=['windows-x64', 'android-arm64', 'android-x86_64'], required=True)
    p.add_argument('--profile', choices=['release', 'debug'], required=True)
    p.add_argument('--component', choices=['sunshine', 'native-clients', 'ndk-dependencies', 'application'], default='sunshine')
    p.add_argument('--ndk', type=Path)
    p.add_argument('--lock', type=Path, default=DEFAULT_LOCK)
    p.add_argument('--work', type=Path, default=REPO / 'build/media-windows')
    p.add_argument('--output', type=Path, default=REPO / 'build/media-release-windows')
    p.add_argument('--expanded-lock', type=Path)
    a = p.parse_args()
    if a.target == 'windows-x64' and a.component == 'native-clients':
        from windows_clients import build as build_clients
        build_clients(a.work.resolve(), a.output.resolve(), a.lock.resolve(), a.expanded_lock)
        return
    if a.target != 'windows-x64' and a.component == 'ndk-dependencies':
        if not a.ndk:
            p.error('NDK依赖构建需要--ndk绝对路径')
        from android_dependencies import build as build_android
        build_android('arm64-v8a' if a.target == 'android-arm64' else 'x86_64', a.ndk.resolve(),
                      a.work.resolve(), a.output.resolve(), a.lock.resolve())
        return
    if a.target != 'windows-x64' or a.component != 'sunshine':
        candidates = [REPO / 'engine/client/windows/CMakeLists.txt', REPO / 'engine/client/android/CMakeLists.txt',
                      REPO / 'engine/host/android/CMakeLists.txt', REPO / 'engine/media-client/CMakeLists.txt']
        present = [str(path.relative_to(REPO)) for path in candidates if path.is_file()]
        p.exit(2, f'待接线：{a.target}/{a.component} 尚无本任务拥有的完整构建入口；检测到源清单：{present}。未生成资产。\n')
    build(a.lock.resolve(), a.work.resolve(), a.output.resolve(), a.profile, a.expanded_lock)


if __name__ == '__main__':
    main()
