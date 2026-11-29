# SPDX-License-Identifier: AGPL-3.0-only
"""仅文件/hash校验：将包长依据绑定到固定上游归档及实际构建源码。"""
import argparse
import hashlib
import json
from pathlib import Path


def verify(sources: Path) -> dict:
    reference = json.loads(Path(__file__).with_name('upstream-evidence.json').read_text(encoding='utf-8'))
    for package in reference['packages']:
        for name, digest in package['files'].items():
            path = sources / package['id'] / name
            actual = hashlib.sha256(path.read_bytes()).hexdigest()
            if actual != digest:
                raise ValueError(f'上游包长依据不匹配，必须重新审核: {path}')
    return reference


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--sources', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    args.output.write_text(json.dumps(verify(args.sources), indent=2) + '\n', encoding='utf-8')
