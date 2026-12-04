# SPDX-License-Identifier: AGPL-3.0-only
import argparse
import hashlib
import json
from pathlib import Path
from inputs import cloud

if __name__ == '__main__':
    cloud(); p = argparse.ArgumentParser(); p.add_argument('root', type=Path); root = p.parse_args().root
    files = {f.relative_to(root).as_posix(): hashlib.sha256(f.read_bytes()).hexdigest()
             for f in sorted(root.rglob('*')) if f.is_file() and f.name != 'asset-hashes.json'
             and not any(x in f.relative_to(root).parts for x in ['tools', 'source', 'driver-build', 'helper-build'])}
    root.mkdir(parents=True, exist_ok=True)
    (root / 'asset-hashes.json').write_text(json.dumps(files, indent=2) + '\n', encoding='utf8')
