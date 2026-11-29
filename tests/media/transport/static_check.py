# SPDX-License-Identifier: AGPL-3.0-only
"""允许本机执行的纯静态检查；不加载动态库、不编译、不运行网络。"""
import ast
import json
from pathlib import Path
import re
import tomllib

here = Path(__file__).resolve().parent
repo = here.parents[2]
for folder in [here, repo / 'engine/media-transport']:
    for path in folder.rglob('*'):
        if not path.is_file() or '__pycache__' in path.parts:
            continue
        data = path.read_bytes()
        assert b'\r' not in data and not data.startswith(b'\xef\xbb\xbf'), path
        text = data.decode('utf-8')
        assert all(line == line.rstrip() for line in text.splitlines()), path
        if path.suffix == '.py':
            ast.parse(text, filename=str(path))
        if path.suffix == '.toml' or path.name == 'Cargo.lock':
            tomllib.loads(text)
workflow = (repo / '.github/workflows/media-transport-control2.yml').read_text(encoding='utf-8')
assert 'branches: [dev2, main2]' in workflow and 'branches: [main2]' in workflow
assert 'test "$HEAD" = dev2' in workflow and 'test "$HEAD_REPO" = "$REPO"' in workflow
assert 'needs: branch-policy' in workflow and 'contents: read' in workflow
assert 'contents: write' not in workflow and 'self-hosted' not in workflow
assert 'ref: 959f725ab9547e41a704ad4ebacf94ab6ae60847' in workflow
assert 'ref: ${{ env.OREACH_SOURCE_SHA }}' in workflow
assert 'route: [quic, tailnet]' in workflow
for action in re.findall(r'uses: (\S+)', workflow):
    assert re.fullmatch(r'[^@]+@[0-9a-f]{40}', action), action
launcher = (here / 'run_cloud.py').read_text(encoding='utf-8')
assert '--skip' not in launcher and 'byte-tests-only' not in launcher
assert '--include-ignored' in launcher and "'--locked'" in launcher
assert 'tailnet_fin_contract_gate' in launcher and 'proof.test_summary' in launcher
assert 'proof.sources' in launcher and 'proof.check_lock' in launcher and 'proof.checksums' in launcher
assert "Cargo.approved.lock" in launcher and "approved: Path" in (here / 'cloud_evidence.py').read_text(encoding='utf-8')
fin = (repo / 'engine/media-transport/src/tailnet.rs').read_text(encoding='utf-8').split('fn finish(')[1]
assert '.shutdown_write(' in fin and 'Unsupported' not in fin
print(json.dumps({'status': 'passed', 'checks': ['UTF-8/LF/AST/TOML', 'branch/read/pinned-source policy',
    'full FIN gate without skip', 'locked dependency identity and evidence wiring', 'real shutdown_write call'],
    'compiled': False, 'network_executed': False}, ensure_ascii=False, indent=2))
