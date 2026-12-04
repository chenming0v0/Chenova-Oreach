# SPDX-License-Identifier: AGPL-3.0-only
"""封存云端实际公共合同测试输出；不执行编译或测试。"""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess

ROOT = Path(__file__).resolve().parents[3]


def sha256(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def expected_tests(root):
    names = []
    for path in sorted((root / 'engine/media-api/tests').glob('*.rs')):
        names.extend(re.findall(r'#\[test\]\s*fn\s+(\w+)\s*\(', path.read_text(encoding='utf-8')))
    if not names or len(names) != len(set(names)):
        raise ValueError('合同测试集合为空或名称重复')
    return names


def check_log(text, expected):
    passed = re.findall(r'^test ([A-Za-z0-9_:]+) \.\.\. ok\s*$', text, re.MULTILINE)
    if len(passed) != len(expected) or set(passed) != set(expected):
        raise ValueError('公共合同测试未逐项完整通过')
    if re.search(r'^test .* \.\.\. (?:FAILED|ignored)', text, re.MULTILINE):
        raise ValueError('公共合同测试出现失败或忽略')
    if 'panicked at' in text or 'test result: FAILED' in text:
        raise ValueError('公共合同测试出现panic或失败')
    summaries = re.findall(r'test result: ok\. (\d+) passed; (\d+) failed; (\d+) ignored;', text)
    if not summaries or sum(int(row[0]) for row in summaries) != len(expected):
        raise ValueError('公共合同执行汇总与精确测试集合不符')
    if any(int(row[1]) or int(row[2]) for row in summaries):
        raise ValueError('公共合同汇总包含失败或忽略')
    return passed


def main():
    if (os.environ.get('GITHUB_ACTIONS') != 'true'
            or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted'
            or os.environ.get('GITHUB_REPOSITORY') != 'chenming0v0/Chenova-Oreach'):
        raise SystemExit('仅封存真实同仓GitHub-hosted合同运行')
    output = ROOT / 'build/stream-contract-evidence'
    output.mkdir(parents=True, exist_ok=True)
    identity = {name: os.environ[name] for name in
                ('GITHUB_SHA', 'GITHUB_RUN_ID', 'GITHUB_RUN_ATTEMPT', 'GITHUB_REPOSITORY')}
    result = {'schema_version': 1, 'kind': 'media_api_contract', 'status': 'failed',
              **identity, 'media_executed': False}
    try:
        result['checkout_sha'] = subprocess.check_output(
            ['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
        if result['checkout_sha'] != identity['GITHUB_SHA']:
            raise ValueError('实际checkout与运行SHA不一致')
        paths = [*sorted((ROOT / 'engine/media-api').rglob('*')),
                 ROOT / 'engine/Cargo.lock', ROOT / 'engine/Cargo.toml', ROOT / 'rust-toolchain.toml',
                 ROOT / '.github/workflows/stream-contract-control2.yml']
        result['source_sha256'] = {path.relative_to(ROOT).as_posix(): sha256(path)
                                  for path in paths if path.is_file() and '__pycache__' not in path.parts}
        names = result['expected_tests'] = expected_tests(ROOT)
        if os.environ.get('TEST_OUTCOME') != 'success':
            raise ValueError('实际Rust测试步骤未成功')
        if (output / 'test-exit-code.txt').read_text().strip() != '0':
            raise ValueError('实际cargo test退出码非零')
        result['passed_tests'] = check_log((output / 'rust-tests.log').read_text(encoding='utf-8'), names)
        result.update(status='passed', tests=len(names), failures=0, ignored=0)
    except Exception as error:
        result['error'] = f'{type(error).__name__}: {error}'
    (output / 'result.json').write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8', newline='\n')
    files = {p.name: {'size': p.stat().st_size, 'sha256': sha256(p)}
             for p in sorted(output.iterdir()) if p.is_file() and p.name != 'manifest.json'}
    (output / 'manifest.json').write_text(json.dumps({'identity': identity, 'files': files}, indent=2) + '\n', encoding='utf-8', newline='\n')
    print(json.dumps({'status': result['status'], 'tests': result.get('tests'), 'error': result.get('error')}, ensure_ascii=False))
    return 0 if result['status'] == 'passed' else 1


if __name__ == '__main__':
    raise SystemExit(main())
