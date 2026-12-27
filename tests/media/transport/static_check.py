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
workflow = (repo / '.github/workflows/media-transport-control.yml').read_text(encoding='utf-8')
entry = (repo / '.github/workflows/ci.yml').read_text(encoding='utf-8')
assert 'push:\n    branches: [dev, main]' in entry and 'pull_request:\n    branches: [dev, main]' in entry
assert 'uses: ./.github/workflows/media-transport-control.yml' in entry and 'workflow_call:' in workflow
assert 'test "$HEAD" = dev' in entry and 'test "$SOURCE_REPO" = "$REPO"' in entry
assert 'media-transport:\n    needs: branch-policy' in entry and 'contents: read' in workflow
assert 'contents: write' not in workflow and 'self-hosted' not in workflow
evidence_source = ast.parse((here / 'cloud_evidence.py').read_text(encoding='utf-8'))
ornova_pin = next(
    ast.literal_eval(node.value)
    for node in ast.walk(evidence_source)
    if isinstance(node, ast.Assign)
    and any(isinstance(target, ast.Name) and target.id == 'ORNOVA_SHA' for target in node.targets)
)
workflow_pin = re.search(
    r'(?ms)^      - name: Checkout fixed Ornova media transport\n.*?'
    r'^          repository: chenming0v0/Chenova-Ornova\n'
    r'          ref: ([0-9a-f]{40})\n',
    workflow,
)
assert re.fullmatch(r'[0-9a-f]{40}', ornova_pin), f'无效Ornova源码SHA: {ornova_pin!r}'
assert workflow_pin, 'workflow缺少固定Ornova源码检出步骤'
assert workflow_pin.group(1) == ornova_pin, (
    f'Ornova固定来源不一致: workflow={workflow_pin.group(1)}, '
    f'cloud_evidence.py={ornova_pin}'
)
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
