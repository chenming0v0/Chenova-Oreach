# SPDX-License-Identifier: AGPL-3.0-only
"""JVM许可收集后封存完整资源。"""
from common import REPO
from windows import seal_resources

if __name__ == '__main__':
    resources = REPO / 'desktopApp/build/generated/appResources'
    # 旧清单不作为其自身输入，避免二次封存形成循环hash。
    (resources / 'common/release-media.json').unlink(missing_ok=True)
    seal_resources(resources)
