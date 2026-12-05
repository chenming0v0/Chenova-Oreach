# SPDX-License-Identifier: AGPL-3.0-only
"""仅云端执行：真实 Sunshine 生命周期，无显示或无构建产物直接失败。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import queue
import shutil
import socket
import subprocess
import threading
import time
from stream_probe_evidence import check_snapshot


class Harness:
    def __init__(self, binary, install, state, base, log):
        self.queue = queue.Queue()
        self.events = []
        self.log = log
        self.counter = 10
        self.process = subprocess.Popen([str(binary), str(install), str(state), str(base)],
                                        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=log,
                                        text=True, encoding='utf-8', cwd=state.parent)
        def reader():
            for line in self.process.stdout:
                value = json.loads(line)
                self.events.append(value)
                self.queue.put(value)
        self.reader = threading.Thread(target=reader, daemon=True)
        self.reader.start()
        try:
            self.wait(lambda v: v.get('event') == 'harness_ready')
        except Exception:
            self.process.kill()
            self.process.wait(timeout=10)
            raise

    def wait(self, predicate, timeout=40):
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            try:
                value = self.queue.get(timeout=min(0.2, max(0.01, end - time.monotonic())))
            except queue.Empty:
                if self.process.poll() is not None:
                    raise RuntimeError(f'harness exited {self.process.returncode}')
                continue
            if predicate(value):
                return value
        raise TimeoutError('harness 响应超时')

    def command(self, command, final=None, **fields):
        self.counter += 1
        request_id = self.counter
        self.process.stdin.write(json.dumps(dict(command=command, request_id=request_id, **fields)) + '\n')
        self.process.stdin.flush()
        predicate = final or (lambda v: True)
        result = self.wait(lambda v: v.get('request_id') == request_id and predicate(v))
        if final is None and result.get('error'):
            raise RuntimeError(result['error'])
        return result

    def prepare(self):
        value = self.command('prepare', lambda v: v.get('error') is not None or (isinstance(v.get('result'), dict) and 'offer' in v['result']))
        if value.get('error'):
            raise RuntimeError(json.dumps(value['error'], ensure_ascii=False))
        return value['result']

    def close(self):
        if self.process.poll() is None:
            result = self.command('stop')
            if result.get('error'):
                raise RuntimeError(result['error'])
            self.command_exit()
        self.reader.join(timeout=3)
        if not self.log.closed:
            self.log.flush()

    def command_exit(self):
        self.process.stdin.write('{"command":"exit"}\n')
        self.process.stdin.flush()
        self.process.wait(timeout=15)


def wait_cleanup(pids, base, timeout=12):
    import psutil
    end = time.monotonic() + timeout
    ports = {base - 5, base, base + 1, base + 9, base + 10, base + 11, base + 21}
    while time.monotonic() < end:
        alive = [pid for pid in pids if psutil.pid_exists(pid)]
        held = [c for c in psutil.net_connections(kind='inet') if c.pid in pids and c.laddr and c.laddr.port in ports]
        if not alive and not held:
            return {'child_pids': pids, 'remaining_processes': [], 'remaining_ports': []}
        time.sleep(0.1)
    raise RuntimeError(f'子进程或端口未清理: {alive}')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--harness', required=True, type=Path)
    parser.add_argument('--install', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    parser.add_argument('--base', type=int, default=48989)
    args = parser.parse_args()
    if os.name != 'nt':
        raise SystemExit('必须在 Windows 交互云端 runner 执行')
    import psutil
    for path in (args.harness, args.install, args.output):
        if not path.is_absolute():
            raise SystemExit('所有路径参数必须为绝对路径')
    args.output.mkdir(parents=True, exist_ok=False)
    # 中文空格路径同时覆盖安装路径、状态目录和不相关 CWD。
    install = args.output / '中文 安装目录'
    shutil.copytree(args.install / 'resources' / 'media' / 'sunshine', install / 'resources' / 'media' / 'sunshine')
    state = args.output / '中文 用户数据'
    state.mkdir()
    report = {'scope': 'windows_host_lifecycle', 'cases': [], 'status': 'failed'}
    log_path = args.output / 'harness-errors.log'
    harness = None
    try:
        with log_path.open('w', encoding='utf-8') as log:
            harness = Harness(args.harness, install, state, args.base, log)
            first = harness.prepare()
            pids = [p.pid for p in psutil.Process(harness.process.pid).children(recursive=True)]
            if not pids:
                raise RuntimeError('Ready 没有真实 Sunshine 子进程')
            probe = check_snapshot(harness.command('snapshot')['result'])
            report['cases'].append({'name': 'unicode_ready', 'status': 'passed', 'prepared': first, 'probe': probe})
            harness.command('stop')
            report['cases'].append({'name': 'stop_cleanup', 'status': 'passed', **wait_cleanup(pids, args.base)})
            second = harness.prepare()
            if second['offer']['server_certificate_sha256'] != first['offer']['server_certificate_sha256']:
                raise RuntimeError('第二次 prepare 丢失持久身份')
            second_probe = check_snapshot(harness.command('snapshot')['result'])
            if second_probe['round'] != 1:
                raise RuntimeError('新进程复用了旧探测轮次')
            report['cases'].append({'name': 'second_prepare_identity', 'status': 'passed', 'probe': second_probe})
            harness.command('bind_local')
            harness.command('arm', attempt_id='cancel-before-prompt', request={'client_unique_id': 'test-client', 'client_name': 'cloud', 'client_certificate': (state / 'media/host-windows/host-cert.pem').read_text(encoding='ascii')})
            pids = [p.pid for p in psutil.Process(harness.process.pid).children(recursive=True)]
            harness.command('cancel_pairing', attempt_id='cancel-before-prompt')
            harness.command('wait_ready')
            wait_cleanup(pids, args.base)
            restarted = harness.command('snapshot')['result']
            check_snapshot(restarted)
            if restarted['diagnostics']['pid'] in pids or restarted['diagnostics']['stream_modes']['stream'] is not None:
                raise RuntimeError('配对取消后复用了进程或流配置证据')
            report['cases'].append({'name': 'armed_cancel_restart', 'status': 'passed', 'snapshot': restarted})
            harness.command('stop')
            occupied = socket.socket()
            occupied.bind(('127.0.0.1', args.base))
            occupied.listen()
            try:
                value = harness.command('prepare', lambda v: v.get('error') is not None)
                if value['error']['code'] != 'port_in_use':
                    raise RuntimeError(value)
            finally:
                occupied.close()
            report['cases'].append({'name': 'port_in_use', 'status': 'passed'})
            # 连续写命令，确保 interrupt 无需等待 prepare 的 future 完成。
            harness.process.stdin.write('{"command":"prepare","request_id":800}\n{"command":"interrupt","request_id":801}\n')
            harness.process.stdin.flush()
            harness.wait(lambda v: v.get('request_id') == 801)
            harness.command('stop')
            report['cases'].append({'name': 'interrupt_during_prepare', 'status': 'passed'})
            harness.prepare()
            pids = [p.pid for p in psutil.Process(harness.process.pid).children(recursive=True)]
            psutil.Process(pids[0]).kill()
            harness.wait(lambda v: v.get('payload', {}).get('event') == 'error')
            harness.command('stop')
            wait_cleanup(pids, args.base)
            report['cases'].append({'name': 'unexpected_host_exit', 'status': 'passed'})
            harness.prepare()
            pids = [p.pid for p in psutil.Process(harness.process.pid).children(recursive=True)]
            harness.process.stdin.write('{"command":"crash"}\n')
            harness.process.stdin.flush()
            harness.process.wait(timeout=10)
            report['cases'].append({'name': 'parent_crash_job_cleanup', 'status': 'passed', **wait_cleanup(pids, args.base)})
            report['events'] = harness.events
            report['status'] = 'passed'
    except Exception as error:
        report['error'] = str(error)
        raise
    finally:
        if harness is not None and harness.process.poll() is None:
            try:
                harness.close()
            except Exception as error:
                report['cleanup_error'] = str(error)
                harness.process.kill()
                harness.process.wait(timeout=10)
        report['source_harness_sha256'] = hashlib.sha256(args.harness.read_bytes()).hexdigest()
        (args.output / 'lifecycle.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')


if __name__ == '__main__':
    main()
