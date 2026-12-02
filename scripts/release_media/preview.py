# SPDX-License-Identifier: AGPL-3.0-only
"""把本次构建的安装包另存为带preview标记的试用包；不是候选，promote拒收。"""
import argparse
import os
from pathlib import Path
import shutil
from common import dump, identity, nonempty, preview, read, require_cloud, sha256


def export(dist, producer, output):
    require_cloud()
    record = read(dist / 'release-candidate.json')
    if not preview() or record.get('status') != 'preview':
        raise ValueError('只有preview模式的构建才能导出试用包')
    short = os.environ['GITHUB_SHA'][:7]
    output.mkdir(parents=True, exist_ok=False)
    assets = {}
    for name, digest in record['assets'].items():
        target = output / name.replace('-control2.1-', f'-control2.1-preview-{short}-')
        shutil.copyfile(nonempty(dist / name), target)
        if target.name == name or sha256(target) != digest:
            raise ValueError('试用包命名或hash不符：' + name)
        assets[target.name] = digest
    native = read(producer)
    dump(output / 'PREVIEW.json', dict(identity(), schema=1, status='preview', promotable=False,
        platform=record['platform'], abi=record.get('abi'), media_e2e='pending',
        note='试用包：未经真实媒体验收，Windows原生依赖锁可能未审核；不得作为正式发布。',
        native_producer={key: native[key] for key in ('source_sha', 'run_id', 'run_attempt')},
        run_url=f'https://github.com/{os.environ["GITHUB_REPOSITORY"]}/actions/runs/{os.environ["GITHUB_RUN_ID"]}',
        assets=assets))


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--dist', type=Path, required=True)
    p.add_argument('--producer', type=Path, required=True)
    p.add_argument('--output', type=Path, required=True)
    a = p.parse_args()
    export(a.dist, a.producer, a.output)
