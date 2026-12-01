# SPDX-License-Identifier: AGPL-3.0-only
"""仅在真正 GitHub Windows runner 显式运行独立配置验证；不触发远端任务。"""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from mode_probe.evidence import current_identity, sha256, verify_bundle, verify_log, verify_runtime


def run_validation(binary, output, bundle, expected, root, require_software=False):
    output.mkdir(parents=True, exist_ok=True)
    log = output / 'mode-probe.log'
    summary = output / 'mode-probe.json'
    # 每次先覆盖状态和日志；失败不能复用上一轮成功摘要。
    result = {'kind': 'moonlight_real_configuration', **expected, 'status': 'running',
              'runner_name': os.environ.get('RUNNER_NAME'), 'timeout_seconds': 180,
              'throughput_measured': False}
    summary.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    log.write_text('', encoding='utf-8')
    try:
        provenance = verify_bundle(bundle, expected, root)
        result.update(provenance)
        binary = binary.resolve(strict=True)
        if sha256(binary) != provenance['binary_sha256']:
            raise ValueError('验证器与同源 producer 不符')
        verify_runtime(binary.parent, provenance)
        # 驱动或join阻塞超过180秒即失败；保留已写出的真实诊断。
        with log.open('w', encoding='utf-8', newline='\n') as stream:
            subprocess.run([str(binary)], cwd=binary.parent, stdout=stream, stderr=subprocess.STDOUT,
                           check=True, timeout=180)
        result.update(verify_log(log, require_software), status='passed')
    except Exception as error:
        result.update(status='failed', error_type=type(error).__name__,
                      error='配置验证超过180秒，进程已终止' if isinstance(error, subprocess.TimeoutExpired) else str(error))
        raise
    finally:
        result['log_sha256'] = sha256(log)
        summary.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--binary', required=True, type=Path)
    parser.add_argument('--bundle', required=True, type=Path, help='同轮 windows-native producer 解包根目录')
    parser.add_argument('--output', required=True, type=Path)
    parser.add_argument('--require-software', action='store_true')
    args = parser.parse_args()
    if os.name != 'nt' or os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('COMPUTERNAME', '').lower() == 'hei1491':
        raise SystemExit('只允许真正 GitHub Windows runner；禁止在 hei1491 执行')
    root = Path(__file__).resolve().parents[4]
    run_validation(args.binary, args.output.resolve(), args.bundle.resolve(), current_identity(root), root,
                   args.require_software)


if __name__ == '__main__':
    main()
