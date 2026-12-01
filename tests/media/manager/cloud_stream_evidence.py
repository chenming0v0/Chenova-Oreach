# SPDX-License-Identifier: AGPL-3.0-only
"""核对真实云端的当前流核心测试清单与固定源码，失败也保留诊断。"""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[3]
TAILNET = 'tailnet_server_first_profile_and_revocation_at_stream_stages'


def test_names(paths):
    names = []
    for path in paths:
        source = (ROOT / path).read_text(encoding='utf-8')
        names.extend(re.findall(r'#\[test\]\s*(?:#\[[^\n]+\]\s*)*fn\s+(\w+)\s*\(', source))
    return sorted(name for name in names if name != TAILNET)


def verify_log(path, expected):
    text = path.read_text(encoding='utf-8')
    passed = re.findall(r'^test (\S+) \.\.\. ok$', text, re.M)
    if sorted(passed) != expected:
        raise ValueError(f'{path.name}方法缺失、重复或多出')
    summaries = re.findall(r'test result: ok\. (\d+) passed; (\d+) failed; (\d+) ignored;', text)
    if not summaries or sum(int(row[0]) for row in summaries) != len(expected) or any(int(b) or int(c) for _, b, c in summaries):
        raise ValueError(f'{path.name}存在失败、忽略或错误统计')
    if re.search(r'test result: FAILED|^error:|^thread .*panicked', text, re.M):
        raise ValueError(f'{path.name}含实际失败')
    return {'passed': len(passed), 'methods': passed, 'sha256': hashlib.sha256(path.read_bytes()).hexdigest()}


def main(output):
    output.mkdir(parents=True, exist_ok=True)
    result = {'kind': 'hosted_current_stream_core', 'source_sha': os.environ.get('GITHUB_SHA'),
              'run_id': os.environ.get('GITHUB_RUN_ID'), 'run_attempt': os.environ.get('GITHUB_RUN_ATTEMPT'),
              'tailnet_dedicated_case': 'pending_separate_real_tsnet_runner', 'media_executed': False}
    try:
        if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted':
            raise ValueError('必须来自真实GitHub hosted runner')
        head = subprocess.check_output(['git', '-C', str(ROOT), 'rev-parse', 'HEAD'], text=True).strip()
        if head != result['source_sha']:
            raise ValueError('检出来源与运行SHA不一致')
        if subprocess.check_output(['git', '-C', str(ROOT), 'status', '--porcelain', '--untracked-files=no'], text=True).strip():
            raise ValueError('运行时受控源码不干净')
        paths = ['engine/media-api/tests/stream_v2.rs', 'tests/media/manager/stream_change.rs',
                 'tests/media/manager/stream_wire.rs', 'tests/media/manager/stream_support.rs',
                 'engine/Cargo.lock', '.github/workflows/stream-manager-control2.yml']
        legacy_paths = ['tests/media/manager/lifecycle.rs', 'tests/media/manager/pairing.rs']
        paths += legacy_paths + ['tests/media/manager/support.rs', 'tests/media/manager/cloud_stream_evidence.py',
                                 'engine/core/Cargo.toml', 'engine/Cargo.toml']
        paths += subprocess.check_output(['git', '-C', str(ROOT), 'ls-files', 'engine/core/src', 'engine/media-api/src'], text=True).splitlines()
        result['sources'] = {p: hashlib.sha256((ROOT / p).read_bytes()).hexdigest() for p in sorted(set(paths))}
        result['contract'] = verify_log(output / 'contract.log', test_names(paths[:1]))
        result['manager'] = verify_log(output / 'manager.log', test_names(paths[1:3]))
        result['legacy_manager'] = verify_log(output / 'legacy-manager.log', test_names(legacy_paths))
        result['status'] = 'passed'
    except Exception as error:
        result['status'] = 'failed'
        result['error'] = str(error)
    (output / 'evidence.json').write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({k: v for k, v in result.items() if k not in {'sources', 'contract', 'manager'}}, ensure_ascii=False))
    return 0 if result['status'] == 'passed' else 1


if __name__ == '__main__':
    raise SystemExit(main(Path(sys.argv[1])))
