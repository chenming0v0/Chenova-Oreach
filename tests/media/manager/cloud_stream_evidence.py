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
        ack_paths = ['tests/media/manager/stream_ack_evidence.rs', 'tests/media/manager/stream_ack_writer.rs']
        verifier_paths = ['tests/media/windows-host/' + name + '.py' for name in
                          ('run_stream_change', 'stream_change_evidence', 'test_stream_change_evidence')]
        result['sources'].update({p: hashlib.sha256((ROOT / p).read_bytes()).hexdigest() for p in ack_paths + verifier_paths})
        result['ack_reader'] = verify_log(output / 'ack.log', test_names(ack_paths[:1]))
        result['ack_writer'] = verify_log(output / 'ack-writer.log',
            ['media::manager::stream_ack_evidence::tests::' + n for n in test_names(ack_paths[1:])])
        sys.path.insert(0, str(ROOT / 'tests/media/windows-host'))
        from stream_change_evidence import read_ack_capture
        import test_stream_change_evidence as verifier_tests
        import unittest
        suite = unittest.defaultTestLoader.loadTestsFromModule(verifier_tests)
        expected = sorted(test.id().rsplit('.', 1)[-1] for group in suite for test in group)
        text = (output / 'ack-verifier.log').read_text(encoding='utf-8')
        actual = sorted(re.findall(r'^(test_\w+) \(.*\) \.\.\. ok$', text, re.M))
        if actual != expected or not re.search(r'^OK$', text, re.M) or re.search(r'FAILED|skipped=', text):
            raise ValueError('Python证据回归清单缺失、失败或跳过')
        result['ack_verifier'] = {'passed': len(actual), 'methods': actual,
            'sha256': hashlib.sha256((output / 'ack-verifier.log').read_bytes()).hexdigest()}
        if (output / 'default-disabled').exists():
            raise ValueError('默认关闭测试产生了采集目录')
        fault = json.loads((output / 'ack-writer-faults/queue-overflow.closed.json').read_bytes())
        if fault['status'] != 'failed' or fault['dropped'] != 2 or fault['summary']['count'] != 1:
            raise ValueError('真实队列溢出没有留下失败封存')
        captures = sorted((output / 'ack').glob('*.jsonl'))
        if len(captures) != 2:
            raise ValueError('两个真实认证ACK测试必须各封存一份Auth文件')
        result['ack_captures'] = []
        for path in captures:
            envelopes = read_ack_capture(path, head, result['run_id'], result['run_attempt'])
            sent = path.with_suffix('.sent.bin')
            if sent.exists():
                import base64
                rows = [json.loads(line) for line in path.read_text().splitlines()]
                if len(envelopes) != 1 or base64.b64decode(rows[1]['raw_body_base64']) != sent.read_bytes():
                    raise ValueError('真实QUIC发送端body与认证reader接收字节不一致')
            elif len(envelopes) != 2:
                raise ValueError('同批准双切缺少两个实际reader ACK')
            result['ack_captures'].append({'file': path.relative_to(output).as_posix(), 'count': len(envelopes),
                'sha256': hashlib.sha256(path.read_bytes()).hexdigest(),
                'closed_sha256': hashlib.sha256(path.with_suffix('.closed.json').read_bytes()).hexdigest()})
        result['status'] = 'passed'
    except Exception as error:
        result['status'] = 'failed'
        result['error'] = str(error)
    (output / 'evidence.json').write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({k: v for k, v in result.items() if k not in {'sources', 'contract', 'manager'}}, ensure_ascii=False))
    return 0 if result['status'] == 'passed' else 1


if __name__ == '__main__':
    raise SystemExit(main(Path(sys.argv[1])))
