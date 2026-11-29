# SPDX-License-Identifier: AGPL-3.0-only
"""给云端各阶段的汇总目录记录BUILD-INFO及完整校验和。"""
import argparse
import json
from pathlib import Path
from provenance import build_info, checksum_directory
from source_lock import dump, load_lock

if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--root', type=Path, required=True)
    p.add_argument('--stage', required=True)
    p.add_argument('--status', required=True, choices=['success', 'failure', 'cancelled', 'blocked'])
    p.add_argument('--source-bundle', type=Path)
    a = p.parse_args()
    a.root.mkdir(parents=True, exist_ok=True)
    info = build_info(load_lock(), a.stage)
    info['status'] = a.status
    info['corresponding_source_artifact'] = f'media-source-license-{info["run_id"]}-{info["run_attempt"]}'
    if a.source_bundle:
        source = json.loads((a.source_bundle / 'BUILD-INFO.json').read_text(encoding='utf-8'))
        if source['source_sha'] != info['source_sha'] or source['lock_sha256'] != info['lock_sha256']:
            raise SystemExit('证据与源码包版本不一致')
        info['corresponding_source'] = {'directory': str(a.source_bundle), 'source_sha': source['source_sha'],
                                      'lock_sha256': source['lock_sha256']}
    dump(a.root / 'SUMMARY-BUILD-INFO.json', info)
    if not (a.root / 'BUILD-INFO.json').exists():
        dump(a.root / 'BUILD-INFO.json', info)
    checksum_directory(a.root)
