# SPDX-License-Identifier: AGPL-3.0-only
"""只做文件、AST和归档核验，不编译、加载或启动任何项目二进制。"""
import argparse
import ast
import hashlib
import json
from pathlib import Path
import sys
import tempfile
import zipfile
sys.dont_write_bytecode = True
from inputs import ROOT, checked_archive, verify_source


def main():
    parser = argparse.ArgumentParser(); parser.add_argument('--scratch', type=Path, required=True)
    scratch = parser.parse_args().scratch.resolve()
    scratch.mkdir(parents=True, exist_ok=True)
    lock = verify_source()
    parsed = []
    for file in sorted(ROOT.rglob('*.py')):
        ast.parse(file.read_text('utf8'), str(file)); parsed.append(file.relative_to(ROOT).as_posix())
    for file in ROOT.rglob('*.json'):
        json.loads(file.read_text('utf8'))
    for file in ROOT.rglob('*'):
        if file.is_file() and file.suffix in {'.cpp', '.h', '.py', '.ps1', '.md', '.json'} and 'licenses' not in file.parts:
            if b'\r' in file.read_bytes(): raise ValueError(f'CRLF in own source: {file}')
    # 实际破坏输入，确认下载校验不能把不同字节当成官方包。
    with tempfile.TemporaryDirectory(dir=scratch) as name:
        temp = Path(name)
        damaged = temp / 'damaged.zip'; damaged.write_bytes(b'not-an-upstream-package')
        try: checked_archive(damaged, lock['source']['sha256'])
        except ValueError: pass
        else: raise AssertionError('corrupt hash accepted')
        traversal = temp / 'traversal.zip'
        with zipfile.ZipFile(traversal, 'w') as z: z.writestr('../outside', 'bad')
        try: checked_archive(traversal, hashlib.sha256(traversal.read_bytes()).hexdigest(), temp / 'out')
        except ValueError: pass
        else: raise AssertionError('unsafe member accepted')
    source = '\n'.join(p.read_text('utf8') for p in (ROOT / 'helper').glob('*.cpp'))
    for forbidden in ['SDC_TOPOLOGY_EXTEND', 'SDC_SAVE_TO_DATABASE', 'SETDISPLAYCOUNT', 'RELOAD_DRIVER']:
        if forbidden in source: raise AssertionError('global display mutation: ' + forbidden)
    for required in ['SwDeviceCreate(', 'SwDeviceClose(', 'SWDeviceLifetimeHandle', 'QueryDisplayConfig(', 'SetDisplayConfig(', 'existing_mttvdd_instance_conflict', 'recovery_target_set_changed']:
        if required not in source: raise AssertionError('missing helper mechanism: ' + required)
    workflow = (ROOT.parent / '.github/workflows/virtual-display-control2.yml').read_text('utf8')
    if 'continue-on-error:' in workflow: raise AssertionError('failure suppression')
    acceptance = (ROOT / 'ci/acceptance.py').read_text('utf8')
    if 'ci/acceptance.py' not in workflow or 'BLOCKED/FAILED' not in acceptance:
        raise AssertionError('missing incomplete-acceptance gate')
    result = {'kind': 'static_only', 'status': 'passed', 'python_asts': parsed,
              'cases': ['complete_source_hashes', 'json_parse', 'lf_own_source', 'corrupt_hash_rejected', 'path_traversal_rejected', 'helper_mechanism_review', 'no_suppressed_workflow_failures'],
              'compiled': False, 'windows_runtime': 'not_run', 'cloud_run': 'not_dispatched'}
    (ROOT / 'audit/static-validation.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf8', newline='\n')
    print(json.dumps(result))


if __name__ == '__main__':
    main()
