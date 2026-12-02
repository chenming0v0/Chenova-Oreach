# SPDX-License-Identifier: AGPL-3.0-only
"""任务 455 临时诊断：实测 stop 返回后的端口占用者与释放耗时。仅用于分支云端验证，不合入 dev。"""
import argparse
import json
import os
from pathlib import Path
import platform
import socket
import subprocess
import sys
import threading
import time

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / 'tests/media/windows-host'))
from run_lifecycle import Harness
from run_protocol_os import Client, configuration, arm, pair, pin_request, completed, CLIENT_ID
import psutil


def port_table(base):
    return {'tcp': [base, base - 5, base + 21, base + 1], 'udp': [base + 9, base + 10, base + 11]}


def bind_census(base):
    """与引擎 preflight 相同的语义：默认选项绑定 127.0.0.1，TCP 再 listen。"""
    busy = {}
    for kind, numbers in port_table(base).items():
        for port in numbers:
            sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM if kind == 'tcp' else socket.SOCK_DGRAM)
            try:
                sock.bind(('127.0.0.1', port))
                if kind == 'tcp':
                    sock.listen()
            except OSError as error:
                busy[f'{kind}/{port}'] = getattr(error, 'winerror', None) or error.errno
            finally:
                sock.close()
    return busy


def owners(base):
    table = port_table(base)
    wanted = set(table['tcp'] + table['udp'])
    rows = []
    for item in psutil.net_connections(kind='inet'):
        if not item.laddr or item.laddr.port not in wanted:
            continue
        name = state = None
        if item.pid:
            try:
                process = psutil.Process(item.pid)
                name, state = process.name(), process.status()
            except psutil.Error as error:
                state = type(error).__name__
        rows.append({'proto': 'tcp' if item.type == socket.SOCK_STREAM else 'udp',
                     'laddr': f'{item.laddr.ip}:{item.laddr.port}',
                     'raddr': f'{item.raddr.ip}:{item.raddr.port}' if item.raddr else None,
                     'status': item.status, 'pid': item.pid, 'process': name, 'process_state': state})
    return rows


def wait_free(base, origin, limit=20.0):
    """轮询直到七个端口都可绑定；返回首次普查、占用者快照和每个端口的释放时刻。"""
    first = bind_census(base)
    record = {'first_census_ms': (time.monotonic() - origin) * 1000, 'first_busy': first,
              'freed_ms': {}, 'owner_snapshots': []}
    if not first:
        return record
    record['owner_snapshots'].append({'at_ms': (time.monotonic() - origin) * 1000, 'rows': owners(base)})
    busy = dict(first)
    marks = [0.1, 0.5, 1.0, 2.0, 5.0, 10.0]
    while busy and time.monotonic() - origin < limit:
        time.sleep(0.002)
        current = bind_census(base)
        now = time.monotonic() - origin
        for key in list(busy):
            if key not in current:
                record['freed_ms'][key] = now * 1000
                del busy[key]
        for key, code in current.items():
            busy.setdefault(key, code)
        if busy and marks and now >= marks[0]:
            marks.pop(0)
            record['owner_snapshots'].append({'at_ms': now * 1000, 'rows': owners(base)})
    record['still_busy'] = busy
    return record


class LogCopier:
    """clear_temporary 会删掉 Sunshine 私有日志；停止期间持续复制以保留退出阶段。"""

    def __init__(self, source):
        self.source, self.content, self.done = source, b'', threading.Event()
        self.thread = threading.Thread(target=self.run, daemon=True)
        self.thread.start()

    def run(self):
        while not self.done.is_set():
            try:
                data = self.source.read_bytes()
                if len(data) >= len(self.content):
                    self.content = data
            except FileNotFoundError:
                # 文件被清理即本轮结束，不能读到下一轮新进程的日志。
                if self.content:
                    return
            except OSError:
                pass
            time.sleep(0.015)

    def finish(self, target):
        self.done.set()
        self.thread.join(2)
        target.write_bytes(self.content)


def environment():
    def run(command):
        try:
            return subprocess.run(command, capture_output=True, text=True, timeout=30).stdout
        except Exception as error:
            return repr(error)
    system = Path(os.environ['SystemRoot']) / 'System32'
    return {'platform': platform.platform(), 'version': platform.version(),
            'qwave_dll': (system / 'qwave.dll').is_file(),
            'dynamic_tcp': run(['netsh', 'int', 'ipv4', 'show', 'dynamicport', 'tcp']),
            'dynamic_udp': run(['netsh', 'int', 'ipv4', 'show', 'dynamicport', 'udp']),
            'excluded_tcp': run(['netsh', 'int', 'ipv4', 'show', 'excludedportrange', 'tcp']),
            'excluded_udp': run(['netsh', 'int', 'ipv4', 'show', 'excludedportrange', 'udp'])}


def prepare(host, base, origin, record, key):
    """第一次 prepare 失败时记录错误并等端口释放后重试，保证后续轮次继续。"""
    started = time.monotonic()
    try:
        ready = host.prepare()
        record[key] = {'ok': True, 'after_stop_ms': (started - origin) * 1000 if origin else None,
                       'duration_ms': (time.monotonic() - started) * 1000}
        return ready
    except RuntimeError as error:
        failed = time.monotonic()
        record[key] = {'ok': False, 'error': str(error),
                       'after_stop_ms': (started - origin) * 1000 if origin else None,
                       'duration_ms': (failed - started) * 1000}
        record[key + '_ports'] = wait_free(base, origin or failed)
        record[key + '_retry_snapshot'] = host.command('snapshot')['result']['diagnostics']
    ready = host.prepare()
    record[key + '_retry'] = {'ok': True}
    return ready


def conflict_cases(host, base, report):
    """prepare 的有限等待：外部短暂占用后释放应成功；全程占用仍应在有限时间内返回 port_in_use。"""
    port = base + 9
    held = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    held.bind(('127.0.0.1', port))
    release = threading.Timer(0.4, held.close)
    started = time.monotonic()
    release.start()
    try:
        host.prepare()
        report['transient_conflict'] = {'ok': True, 'duration_ms': (time.monotonic() - started) * 1000}
    except RuntimeError as error:
        report['transient_conflict'] = {'ok': False, 'error': str(error),
                                        'duration_ms': (time.monotonic() - started) * 1000}
    finally:
        release.join()
    host.command('stop')
    held = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    held.bind(('127.0.0.1', port))
    started = time.monotonic()
    try:
        host.prepare()
        report['persistent_conflict'] = {'ok': False, 'error': 'prepare 在端口被占用时意外成功'}
        host.command('stop')
    except RuntimeError as error:
        report['persistent_conflict'] = {'ok': '"port_in_use"' in str(error), 'error': str(error),
                                         'duration_ms': (time.monotonic() - started) * 1000}
    finally:
        held.close()


def run(args):
    sys.setswitchinterval(0.0005)
    output = args.output
    output.mkdir(parents=True, exist_ok=False)
    state = output / 'host-state'
    state.mkdir()
    private = state / 'media/host-windows'
    report = {'environment': environment(), 'base': args.base, 'initial_busy': bind_census(args.base),
              'initial_owners': owners(args.base), 'iterations': [], 'status': 'failed'}
    plan = [('immediate', 'reproduce'), ('immediate', 'measure'), ('immediate', 'reproduce'),
            ('immediate', 'measure'), ('stream_3s', 'reproduce'), ('stream_3s', 'measure'),
            ('stop_connected', 'reproduce'), ('stop_connected', 'measure'),
            ('immediate', 'reproduce'), ('immediate', 'measure'), ('stream_3s', 'measure', 20000)]
    host = client = None
    log = (output / 'harness-errors.log').open('w', encoding='utf-8')
    store = {'gamestream/v1/local/client_unique_id': CLIENT_ID.encode()}
    try:
        host = Harness(args.harness, args.install, state, args.base, log)
        first = {}
        ready = prepare(host, args.base, None, first, 'prepare')
        report['first_prepare'] = first
        for index, (variant, mode, *budget) in enumerate(plan):
            budget = budget[0] if budget else 8000
            item = {'index': index, 'variant': variant, 'mode': mode, 'budget_kbps': budget}
            report['iterations'].append(item)
            snapshot = host.command('snapshot')['result']
            pid = snapshot['diagnostics']['pid']
            item['sunshine_pid'] = pid
            item['children'] = [{'pid': p.pid, 'name': p.name()} for p in
                                psutil.Process(host.process.pid).children(recursive=True)]
            config = configuration(args.base, ready['offer']['server_certificate_sha256'])
            config.update(context=dict(media_id=9, wire_media_id=2, session_id='local-os-harness', generation=1),
                          endpoint=ready['endpoint'], offer=ready['offer'])
            config['options'].update(width=1280, height=720, fps=30, bitrate_kbps=budget, audio='muted')
            host.command('validate_options', final=lambda v: True, options=config['options'])
            client = Client(args.library, store)
            client.configure(config)
            if index == 0:
                attempt = 'tmp455-baseline'
                arm(host, attempt, '3141')
                host.command('pin', request=pin_request(attempt, '3141'))
                pair(client, '3141', attempt)
                completed(host, attempt, True)
            else:
                host.command('bind_local')
                pair(client, '0000', f'tmp455-{index}')
            client.launch()
            started = time.monotonic()
            client.call('start', client.handle)
            if not client.frame_ready.wait(15):
                raise AssertionError('没有真实编码访问单元')
            item['first_frame_ms'] = (time.monotonic() - started) * 1000
            deadline = time.monotonic() + 10
            while True:
                item['observed_stream'] = host.command('snapshot')['result']['diagnostics']['stream_modes']['stream']
                if item['observed_stream'] is not None:
                    break
                if time.monotonic() >= deadline:
                    raise AssertionError('没有实际编码配置观察')
                time.sleep(.05)
            if variant == 'stream_3s':
                time.sleep(3)
            item['active_owners'] = owners(args.base)
            exit_info = {}

            def waiter(target=pid, info=exit_info):
                try:
                    code = psutil.Process(target).wait(timeout=30)
                    info.update(exit_code=code, at=time.monotonic())
                except psutil.NoSuchProcess:
                    info.update(exit_code=None, at=time.monotonic(), note='already_gone')
                except Exception as error:
                    info.update(error=repr(error), at=time.monotonic())

            watcher = threading.Thread(target=waiter, daemon=True)
            watcher.start()
            copier = LogCopier(private / 'sunshine-private.log')
            if variant != 'stop_connected':
                closing = time.monotonic()
                client.close()
                client = None
                item['client_close_ms'] = (time.monotonic() - closing) * 1000
            stopping = time.monotonic()
            host.command('stop')
            stop_origin = time.monotonic()
            item['stop_ms'] = (stop_origin - stopping) * 1000
            if mode == 'measure':
                item['ports_after_stop'] = wait_free(args.base, stop_origin)
            else:
                # 与 run_exact_modes.py 相同：stop 之后只做一次 snapshot 就立刻 prepare。
                host.command('snapshot')
            ready = prepare(host, args.base, stop_origin, item, 'next_prepare')
            watcher.join(5)
            item['sunshine_exit'] = {'exit_code': exit_info.get('exit_code'), 'note': exit_info.get('note'),
                                     'error': exit_info.get('error'),
                                     'relative_to_stop_return_ms': (exit_info['at'] - stop_origin) * 1000
                                     if 'at' in exit_info else None}
            copier.finish(output / f'sunshine-{index}.log')
            if client is not None:
                closing = time.monotonic()
                try:
                    client.close()
                except Exception as error:
                    item['client_close_error'] = str(error)
                client = None
                item['client_close_after_stop_ms'] = (time.monotonic() - closing) * 1000
        host.command('stop')
        conflict_cases(host, args.base, report)
        failures = []
        for item in report['iterations']:
            if not item['next_prepare']['ok']:
                failures.append(f"#{item['index']} stop 后立即 prepare 失败")
            if item.get('ports_after_stop', {}).get('first_busy'):
                failures.append(f"#{item['index']} stop 返回时端口仍被占用")
        failures += [name for name in ('transient_conflict', 'persistent_conflict') if not report[name]['ok']]
        report['failures'] = failures
        if failures:
            raise AssertionError('；'.join(failures))
        report['status'] = 'passed'
    except Exception as error:
        report['error'] = repr(error)
        raise
    finally:
        for resource in (client, host):
            if resource is not None:
                try:
                    resource.close()
                except Exception as error:
                    report.setdefault('cleanup_errors', []).append(str(error))
        log.close()
        (output / 'diag.json').write_text(json.dumps(report, indent=2, ensure_ascii=False) + '\n', encoding='utf-8')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    for name in ('harness', 'install', 'library', 'output'):
        parser.add_argument('--' + name, type=Path, required=True)
    parser.add_argument('--base', type=int, default=48989)
    arguments = parser.parse_args()
    if os.name != 'nt' or os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted':
        parser.error('只允许 GitHub-hosted Windows 云端运行')
    run(arguments)
