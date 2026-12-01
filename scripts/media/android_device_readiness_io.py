# SPDX-License-Identifier: AGPL-3.0-only
"""云端执行边界、单一预算和逐命令证据。"""
import hashlib
import json
import math
import os
from pathlib import Path
import platform
import re
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[2]


class Blocked(RuntimeError):
    def __init__(self, reason):
        super().__init__(reason)
        self.reason = reason


def require_hosted():
    env = os.environ
    hosts = [platform.node(), env.get('COMPUTERNAME', ''), env.get('RUNNER_NAME', '')]
    if (sys.platform != 'linux' or env.get('GITHUB_ACTIONS') != 'true'
            or env.get('RUNNER_ENVIRONMENT') != 'github-hosted' or env.get('RUNNER_OS') != 'Linux'
            or env.get('GITHUB_SERVER_URL') != 'https://github.com'
            or any('hei1491' in host.lower() for host in hosts)):
        raise Blocked('github_hosted_linux_required')


def identity_from_env(env, serial, phase, label):
    identity = {key: env.get(value, '') for key, value in {
        'repository': 'GITHUB_REPOSITORY', 'source_sha': 'GITHUB_SHA',
        'run_id': 'GITHUB_RUN_ID', 'run_attempt': 'GITHUB_RUN_ATTEMPT'}.items()}
    if (not re.fullmatch(r'[\w.-]+/[\w.-]+', identity['repository'])
            or not re.fullmatch(r'[0-9a-f]{40}', identity['source_sha'])
            or not re.fullmatch(r'[1-9][0-9]*', identity['run_id'])
            or not re.fullmatch(r'[1-9][0-9]*', identity['run_attempt'])
            or not re.fullmatch(r'emulator-[0-9]+', serial)
            or phase not in {'boot', 'pre-case'} or not label.strip()):
        raise Blocked('invalid_run_identity')
    return dict(identity, serial=serial, phase=phase, label=label)


class CloudRunner:
    def run(self, argv, timeout):
        # 每次执行都检查真实进程环境，注入测试不通过此边界。
        require_hosted()
        return subprocess.run(argv, capture_output=True, timeout=timeout, check=False)


class Budget:
    def __init__(self, seconds, clock=time.monotonic, sleep=time.sleep):
        if not math.isfinite(seconds) or not 0 < seconds <= 360:
            raise ValueError('timeout must be in (0, 360] seconds')
        self.clock, self.sleep = clock, sleep
        self.start = clock()
        self.deadline = self.start + seconds

    def remaining(self):
        left = self.deadline - self.clock()
        if left <= 0:
            raise Blocked('total_budget_exhausted')
        return left

    def pause(self):
        self.sleep(min(2, self.remaining()))


def dump(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8', newline='\n')


class Evidence:
    def __init__(self, root, identity, runner, budget):
        self.root = Path(root)
        self.root.mkdir(parents=True, exist_ok=False)
        self.runner, self.budget = runner, budget
        self.files, self.commands = [], []
        self.result = dict(schema_version=1, **identity, status='pending', reason='',
                           execution='github-hosted' if isinstance(runner, CloudRunner) else 'injected-mock',
                           snapshots=[], recoveries=[], boot_id=None)
        self.save('helper-sources.json', json.dumps({p.name: hashlib.sha256(p.read_bytes()).hexdigest()
            for p in sorted(Path(__file__).parent.glob('android_device_readiness*.py'))}, indent=2).encode())
        dump(self.root / 'result.json', self.result)

    def save(self, name, data):
        (self.root / name).write_bytes(data)
        self.files.append({'path': name, 'bytes': len(data), 'sha256': hashlib.sha256(data).hexdigest()})

    def command(self, label, argv, *, allow_failure=False, suffix='txt'):
        timeout = min(15, self.budget.remaining())
        stem = f'{len(self.commands) + 1:04d}-{label}'
        record = {'argv': argv, 'timeout_seconds': timeout,
                  'elapsed_start': self.budget.clock() - self.budget.start,
                  'stdout': stem + '.stdout.' + suffix, 'stderr': stem + '.stderr.txt'}
        self.commands.append(record)
        try:
            result = self.runner.run(argv, timeout)
        except (subprocess.TimeoutExpired, OSError) as exc:
            stdout, stderr = getattr(exc, 'stdout', b'') or b'', getattr(exc, 'stderr', b'') or b''
            record.update(returncode=None, error=type(exc).__name__)
            self.save(record['stdout'], stdout)
            self.save(record['stderr'], stderr or str(exc).encode())
            raise Blocked('tool_timeout' if isinstance(exc, subprocess.TimeoutExpired) else 'tool_unavailable') from exc
        record['returncode'] = result.returncode
        self.save(record['stdout'], result.stdout)
        self.save(record['stderr'], result.stderr)
        self.budget.remaining()
        if result.returncode and not allow_failure:
            raise Blocked('tool_failed:' + label)
        return result

    def adb(self, label, *args, **kwargs):
        return self.command(label, ['adb', '-s', self.result['serial'], *args], **kwargs)

    def finish(self, reason=None):
        self.result.update(status='blocked' if reason else 'ready', reason=reason or 'system_ui_ready',
                           elapsed_seconds=self.budget.clock() - self.budget.start)
        self.save('commands.json', (json.dumps(self.commands, ensure_ascii=False, indent=2) + '\n').encode())
        self.result['files'] = self.files
        dump(self.root / 'result.json', self.result)
        paths = sorted(path for path in self.root.iterdir() if path.is_file())
        (self.root / 'SHA256SUMS').write_text(''.join(
            f'{hashlib.sha256(path.read_bytes()).hexdigest()}  {path.name}\n' for path in paths),
            encoding='utf-8', newline='\n')
        return self.result
