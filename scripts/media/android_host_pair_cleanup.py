# SPDX-License-Identifier: AGPL-3.0-only
"""只处理本轮 AVD 会话与证据日志写入者；真实操作限 GitHub-hosted Linux。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import signal
import time

from android_device_readiness_io import dump, require_hosted

ROLES = {'host': (5554, 5555), 'client': (5556, 5557)}


def process_record(path):
    try:
        fields = (path / 'stat').read_text().rsplit(') ', 1)[1].split()
    except (FileNotFoundError, ProcessLookupError):
        return None
    return {'pid': int(path.name), 'state': fields[0], 'ppid': int(fields[1]),
            'session': int(fields[3]), 'start_ticks': int(fields[19])}


def identity(process):
    return process['pid'], process['start_ticks']


def live(process):
    return process['state'] not in {'Z', 'X'}


def log_hashes(root):
    return {p.name: hashlib.sha256(p.read_bytes()).hexdigest()
            for p in sorted(root.glob('emulator-*.log'))}


class LinuxRuntime:
    def __init__(self, proc_root=Path('/proc')):
        self.proc_root = proc_root

    clock = staticmethod(time.monotonic)
    sleep = staticmethod(time.sleep)

    def snapshot(self, root):
        logs = {(p.stat().st_dev, p.stat().st_ino) for p in root.glob('emulator-*.log')}
        result = {}
        for path in self.proc_root.iterdir():
            if not path.name.isdigit():
                continue
            try:
                if path.stat().st_uid != os.getuid():
                    continue
                process = process_record(path)
                if process is None:
                    continue
                process['log_writer'] = False
                if live(process) and logs:
                    try:
                        descriptors = list((path / 'fd').iterdir())
                    except PermissionError:
                        # 同 UID 但权限域不同的系统进程不允许读取描述符；它不可能持有本轮日志。
                        descriptors = []
                    for fd in descriptors:
                        try:
                            stat = fd.stat()
                            if (stat.st_dev, stat.st_ino) in logs:
                                flags = re.search(r'^flags:\s+([0-7]+)$',
                                    (path / 'fdinfo' / fd.name).read_text(), re.MULTILINE)
                                if flags is None:
                                    raise ValueError('Missing descriptor access flags')
                                if int(flags[1], 8) & os.O_ACCMODE:
                                    process['log_writer'] = True
                        except (FileNotFoundError, ProcessLookupError, PermissionError):
                            continue
                result[process['pid']] = process
            except (FileNotFoundError, ProcessLookupError):
                continue
        return result

    def send(self, process, signum):
        # PID 身份再次核对，绝不按进程名批量终止。
        current = process_record(self.proc_root / str(process['pid']))
        if current and live(current) and identity(current) == identity(process):
            try:
                os.kill(process['pid'], signum)
            except ProcessLookupError:
                pass

    def ports(self, wanted):
        result = {str(port): [] for port in wanted}
        for protocol in ('tcp', 'tcp6', 'udp', 'udp6'):
            for line in (self.proc_root / 'net' / protocol).read_text().splitlines()[1:]:
                fields = line.split()
                port = str(int(fields[1].split(':')[1], 16))
                if port in result and (protocol.startswith('udp') or fields[3] == '0A'):
                    result[port].append({'protocol': protocol, 'address': fields[1], 'state': fields[3]})
        return result


def owners_and_pids(root):
    owners, pids, errors = [], {}, []
    for role in ROLES:
        pid_path = root / f'emulator-{role}.pid'
        owner_path = root / f'emulator-{role}-owner.json'
        if pid_path.exists():
            pids[role] = int(pid_path.read_text().strip())
        if owner_path.exists():
            owner = json.loads(owner_path.read_text())
            if owner['pid'] != pids.get(role) or owner['session'] != owner['pid']:
                errors.append(f'{role}: launcher identity mismatch')
            else:
                owners.append(owner)
        elif role in pids:
            errors.append(f'{role}: missing launcher identity')
    return owners, pids, errors


def owned_processes(snapshot, owners, known):
    sessions = {p['session'] for p in owners
                if p['pid'] not in snapshot or identity(snapshot[p['pid']]) == identity(p)}
    selected = {pid: p for pid, p in snapshot.items()
                if p['session'] in sessions or p['log_writer'] or identity(p) in known}
    # 同时记住仍在原父进程下、但已脱离会话的本任务子进程。
    while True:
        children = {pid: p for pid, p in snapshot.items() if p['ppid'] in selected and pid not in selected}
        if not children:
            break
        selected.update(children)
    known.update({identity(p): p for p in selected.values()})
    return {pid: p for pid, p in selected.items() if live(p)}


def stop(root, runtime, term_seconds=10, kill_seconds=5):
    owners, pids, errors = owners_and_pids(root)
    known, signals, remaining, snapshot = {}, [], {}, {}
    result = {'schema_version': 1, 'status': 'failed', 'errors': errors, 'signals': signals}
    stopped = []
    try:
        for signal_name, signum, seconds in (('SIGTERM', signal.SIGTERM, term_seconds), ('SIGKILL', 9, kill_seconds)):
            deadline, sent = runtime.clock() + seconds, set()
            while True:
                snapshot = runtime.snapshot(root)
                remaining = owned_processes(snapshot, owners, known)
                if not remaining:
                    break
                for process in remaining.values():
                    if identity(process) not in sent:
                        runtime.send(process, signum)
                        sent.add(identity(process))
                        signals.append({'pid': process['pid'], 'start_ticks': process['start_ticks'],
                                        'signal': signal_name})
                left = deadline - runtime.clock()
                if left <= 0:
                    break
                runtime.sleep(min(0.1, left))
            if not remaining:
                break
        ports = runtime.ports([port for role in pids for port in ROLES[role]])
        stopped = [pid for pid in pids.values() if pid not in snapshot or not live(snapshot[pid])]
        result.update(status='passed' if not errors and not remaining and not any(ports.values()) else 'failed',
                      observed_processes=list(known.values()), remaining_processes=list(remaining.values()),
                      ports=ports, stopped_pids=stopped)
    except (OSError, ValueError) as exc:
        errors.append(f'{type(exc).__name__}: {exc}')
    dump(root / 'emulator-stop.json', result)
    (root / 'emulator-stopped-pids.txt').write_text(''.join(f'{pid}\n' for pid in stopped), encoding='utf-8', newline='\n')
    return result


def finalize(root, business_exit, cleanup_exit, suite_complete):
    owners, pids, errors = owners_and_pids(root)
    path = root / 'emulator-stop.json'
    stopped = json.loads(path.read_text()) if path.exists() else {}
    waits = []
    for line in (root / 'emulator-waits.tsv').read_text().splitlines():
        role, pid, status, code = line.split('\t')
        waits.append({'role': role, 'pid': int(pid), 'status': status, 'exit_code': int(code)})
    if cleanup_exit or stopped.get('status') != 'passed':
        errors.append('bounded process cleanup failed')
    for role, pid in pids.items():
        matched = [item for item in waits if item['role'] == role and item['pid'] == pid and item['status'] == 'waited']
        if len(matched) != 1 or matched[0]['exit_code'] == 127 or pid not in stopped.get('stopped_pids', []):
            errors.append(f'{role}: child not reaped')
    code = business_exit or (1 if errors or not suite_complete else 0)
    result = {'schema_version': 1, 'status': 'failed' if errors else 'passed', 'errors': errors,
              'business_exit_code': business_exit, 'exit_code': code, 'waits': waits,
              'log_sha256': log_hashes(root)}
    dump(root / 'emulator-cleanup.json', result)
    state_path = root / 'collection-state.json'
    state = json.loads(state_path.read_text()) if state_path.exists() else {'schema_version': 1}
    state.update(exit_code=code, business_exit_code=business_exit, emulator_cleanup_status=result['status'])
    if code:
        state.update(status='failed', failure_stage='avd_boot_or_host_pair_suite' if business_exit else 'avd_cleanup')
    dump(state_path, state)
    return code


def verify(root, runtime):
    owners, pids, errors = owners_and_pids(root)
    cleanup_path = root / 'emulator-cleanup.json'
    cleanup = json.loads(cleanup_path.read_text()) if cleanup_path.exists() else {}
    if pids and cleanup.get('status') != 'passed':
        errors.append('successful emulator cleanup record required')
    if cleanup.get('log_sha256', {}) != log_hashes(root):
        errors.append('emulator log changed after cleanup')
    remaining = owned_processes(runtime.snapshot(root), owners, {})
    ports = runtime.ports([port for role in pids for port in ROLES[role]])
    if remaining or any(ports.values()):
        errors.append('emulator process, evidence writer or port still active')
    result = {'schema_version': 1, 'status': 'failed' if errors else 'passed', 'errors': errors,
              'remaining_processes': list(remaining.values()), 'ports': ports,
              'started_roles': list(pids), 'log_sha256': log_hashes(root)}
    dump(root / 'emulator-seal-check.json', result)
    return result


def launch(root, role, command):
    os.setsid()
    process = process_record(Path('/proc') / str(os.getpid()))
    if process is None or process['session'] != process['pid']:
        raise ValueError('Emulator session was not isolated')
    dump(root / f'emulator-{role}-owner.json', dict(process, role=role))
    os.execv(command[0], command)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=('launch', 'stop', 'finalize', 'verify'))
    parser.add_argument('--root', required=True, type=Path)
    parser.add_argument('--role', choices=tuple(ROLES))
    parser.add_argument('--business-exit', type=int, default=0)
    parser.add_argument('--cleanup-exit', type=int, default=0)
    parser.add_argument('--suite-complete', choices=('true', 'false'), default='false')
    args, command = parser.parse_known_args(argv)
    require_hosted()
    if args.action == 'launch':
        if not args.role or not command or command[0] != '--' or len(command) < 2:
            parser.error('launch requires --role and -- emulator argv')
        launch(args.root, args.role, command[1:])
    elif command:
        parser.error('unexpected arguments')
    elif args.action == 'stop':
        return 0 if stop(args.root, LinuxRuntime())['status'] == 'passed' else 1
    elif args.action == 'finalize':
        return finalize(args.root, args.business_exit, args.cleanup_exit, args.suite_complete == 'true')
    elif args.action == 'verify':
        return 0 if verify(args.root, LinuxRuntime())['status'] == 'passed' else 1
    return 1


if __name__ == '__main__':
    raise SystemExit(main())
