# SPDX-License-Identifier: AGPL-3.0-only
"""任务46构建入口；其他媒体模块需要具体目标装配后才能构建。"""
import argparse
from pathlib import Path
from source_lock import DEFAULT_LOCK, REPO
from windows_sunshine import build


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--target', choices=['windows-x64', 'android-arm64', 'android-x86_64'], required=True)
    p.add_argument('--profile', choices=['release', 'debug'], required=True)
    p.add_argument('--component', choices=['sunshine', 'application'], default='sunshine')
    p.add_argument('--lock', type=Path, default=DEFAULT_LOCK)
    p.add_argument('--work', type=Path, default=REPO / 'build/media-windows')
    p.add_argument('--output', type=Path, default=REPO / 'build/media-release-windows')
    p.add_argument('--expanded-lock', type=Path)
    a = p.parse_args()
    if a.target != 'windows-x64' or a.component != 'sunshine':
        candidates = [REPO / 'engine/client/windows/CMakeLists.txt', REPO / 'engine/client/android/CMakeLists.txt',
                      REPO / 'engine/host/android/CMakeLists.txt', REPO / 'engine/media-client/CMakeLists.txt']
        present = [str(path.relative_to(REPO)) for path in candidates if path.is_file()]
        p.exit(2, f'待接线：{a.target}/{a.component} 尚无本任务拥有的完整构建入口；检测到源清单：{present}。未生成资产。\n')
    build(a.lock.resolve(), a.work.resolve(), a.output.resolve(), a.profile, a.expanded_lock)


if __name__ == '__main__':
    main()
