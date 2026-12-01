# SPDX-License-Identifier: AGPL-3.0-only
"""仅在真正 GitHub Windows runner 显式运行独立配置验证；不触发远端任务。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from check_mode_probe import IMPLEMENTATION, MARKER, verify_diagnostic


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--binary', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    parser.add_argument('--require-software', action='store_true')
    args = parser.parse_args()
    if os.name != 'nt' or os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('COMPUTERNAME', '').lower() == 'hei1491':
        raise SystemExit('只允许真正 GitHub Windows runner；禁止在 hei1491 执行')
    binary = args.binary.resolve(strict=True)
    output = args.output.resolve(); output.mkdir(parents=True, exist_ok=True)
    log = output / 'mode-probe.log'
    summary = output / 'mode-probe.json'
    summary.unlink(missing_ok=True)
    # 有界进程超时保留原始输出；若驱动阻塞join则失败，不能输出成功摘要。
    with log.open('w', encoding='utf-8', newline='\n') as stream:
        subprocess.run([str(binary)], cwd=binary.parent, stdout=stream, stderr=subprocess.STDOUT, check=True, timeout=180)
    text = log.read_text(encoding='utf-8')
    records = [json.loads(line.split(MARKER, 1)[1]) for line in text.splitlines() if MARKER in line]
    assert len(records) == 3 and all(row['implementation'] == IMPLEMENTATION for row in records)
    assert len({row['process_id'] for row in records}) == 1
    assert [row['probe_id'] for row in records] == [1, 2, 3]
    assert all(records[i]['observed_monotonic_us'] < records[i + 1]['observed_monotonic_us'] for i in range(2))
    results = [verify_diagnostic(row, args.require_software and index != 1) for index, row in enumerate(records)]
    assert results[0]['available'] and results[2]['available']
    assert records[1]['reason'] == 'sdl_video_initialization_failed' and not results[1]['available']
    marker = 'OREACH_MODE_PROBE_LIFECYCLE '
    lifecycle = [json.loads(line.split(marker, 1)[1]) for line in text.splitlines() if marker in line]
    assert lifecycle == [{'version': 1, 'bridge_wait_wake_stop': True, 'projection_cases': 32,
                          'active_isolation': True, 'initialization_failure_recovered': True,
                          'decoder_failure_released': True, 'resources_released': True, 'throughput_measured': False}]
    root = Path(__file__).resolve().parents[4]
    result = {'kind': 'moonlight_real_configuration', 'source_sha': os.environ.get('GITHUB_SHA'),
              'run_id': os.environ.get('GITHUB_RUN_ID'), 'run_attempt': os.environ.get('GITHUB_RUN_ATTEMPT'),
              'runner_name': os.environ.get('RUNNER_NAME'), 'binary_sha256': hashlib.sha256(binary.read_bytes()).hexdigest(),
              'source_manifest_sha256': hashlib.sha256((root / 'engine/client/windows/sources.json').read_bytes()).hexdigest(),
              'log_sha256': hashlib.sha256(log.read_bytes()).hexdigest(), 'probes': results, 'lifecycle': lifecycle[0]}
    summary.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')


if __name__ == '__main__':
    main()
