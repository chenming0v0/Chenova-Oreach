# SPDX-License-Identifier: AGPL-3.0-only
"""仅云端下载和展开固定 Microsoft NuGet SDK/WDK，不安装本机工具链。"""
import argparse
import json
from pathlib import Path
from inputs import ROOT, cloud, fetch, checked_archive

if __name__ == '__main__':
    cloud()
    parser = argparse.ArgumentParser(); parser.add_argument('--output', type=Path, required=True)
    out = parser.parse_args().output.resolve(); out.mkdir(parents=True, exist_ok=True)
    lock = json.loads((ROOT / 'ci/toolchain.lock.json').read_text('utf8'))
    for item in lock['packages']:
        archive = out / (item['id'] + '.nupkg')
        fetch(item['url'], archive, item['sha256'])
        # 微软包里存在 c/tools// 路径，标准化后仍在归档根内。
        checked_archive(archive, item['sha256'], out / item['id'])
    (out / 'verified-inputs.json').write_text(json.dumps(lock, indent=2) + '\n', encoding='utf8')
