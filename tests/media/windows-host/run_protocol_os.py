# SPDX-License-Identifier: AGPL-3.0-only
"""云端真实受控 host + 公共 client ABI + OS 窗口；不冒充平台呈现验收。"""
import argparse
import ctypes as C
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import time
from concurrent.futures import ThreadPoolExecutor

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'protocol'))
from native_client import Client, NativeError, U32, data, configuration
from run_lifecycle import Harness, wait_cleanup
from protocol_input import run_input_checks, window_snapshot

CLIENT_ID = 'a183fae159bd0123'


def completed(host, attempt, success):
    failure = None if success else dict(code='pairing_failed', stage='pairing', detail='公共 client 上游挑战校验失败', retryable=True, upstream_code=None)
    host.command('completed', message=dict(schema_version=1, session_id='local-os-harness', media_id=2, generation=1,
                                           attempt_id=attempt, payload=dict(kind='completed', success=success, error=failure)))


def authorize(host, client, attempt):
    host.command('bind_local')
    response = host.command('arm', attempt_id=attempt, request=dict(client_unique_id=CLIENT_ID,
                             client_name='Oreach OS harness', client_certificate=client.certificate()))
    certificate = response['result']['server_certificate']
    client.authenticate(certificate, attempt, generation=1)
    completed(host, attempt, True)
    return certificate


def input_events(client, events):
    raw, body = data(json.dumps(dict(schema_version=1, media_id=9, generation=1, events=events)).encode())
    count = U32()
    client.call('input', client.handle, C.byref(body), C.byref(count))
    if count.value != len(events):
        raise AssertionError('输入批次未完整接受')


def run(args):
    import psutil
    output = args.output
    output.mkdir(parents=True, exist_ok=False)
    state = output / '私有 host 状态'
    state.mkdir()
    report = dict(scope='host_protocol_and_os_input', presented_frames=0, status='failed', checks={},
                  source_sha=os.environ.get('GITHUB_SHA'), run_id=os.environ.get('GITHUB_RUN_ID'),
                  run_attempt=os.environ.get('GITHUB_RUN_ATTEMPT'), repository=os.environ.get('GITHUB_REPOSITORY'))
    folder = Path(__file__).resolve().parent
    report['input_source_sha256'] = {name: hashlib.sha256((folder / name).read_bytes()).hexdigest()
                                    for name in ('run_protocol_os.py', 'protocol_input.py', 'os_window.cpp',
                                                 'verify_os_evidence.py', 'test_protocol_input.py')}
    report['input_binary_sha256'] = {name: hashlib.sha256(getattr(args, name).read_bytes()).hexdigest()
                                    for name in ('harness', 'window', 'library')}
    host = client = window = None
    log = (output / 'harness-errors.log').open('w', encoding='utf-8')
    try:
        host = Harness(args.harness, args.install, state, args.base, log)
        ready = host.prepare()
        report['prepared'] = ready
        config = configuration(args.base, ready['offer']['server_certificate_sha256'])
        config.update(context=dict(media_id=9, wire_media_id=2, session_id='local-os-harness', generation=1),
                      endpoint=ready['endpoint'], offer=ready['offer'])
        config['options']['audio'] = 'muted'
        store = {'gamestream/v1/local/client_unique_id': CLIENT_ID.encode()}
        client = Client(args.library, store)
        client.configure(config)
        server_certificate = authorize(host, client, 'first-connection')
        report['checks']['session_certificate_verified'] = True
        apps = [item for item in client.list_apps() if item['app_name'] == 'Desktop']
        if len(apps) != 1 or not apps[0]['app_id']:
            raise AssertionError('真实 applist 没有唯一 Desktop')
        report['checks']['actual_application'] = apps[0]
        client.close(); client = None
        window_file = output / 'window-current.json'
        window = subprocess.Popen([str(args.window), str(window_file)])
        before = window_snapshot(window_file, lambda v: v['frame'] >= 3 and v['hwnd'] != 0,
                                 evidence=report, target={'pid': window.pid})
        display = ready['offer']['display']
        client = Client(args.library, store, output / 'received.h264')
        client.configure(config)
        client.certificate()
        client.authenticate(server_certificate, 'restore', generation=1)
        client.launch()
        started = time.monotonic()
        client.call('start', client.handle)
        if not client.frame_ready.wait(10):
            raise AssertionError('未收到真实 H.264 访问单元')
        report['first_access_unit_ms'] = (time.monotonic() - started) * 1000
        report['checks']['os_input'] = run_input_checks(
            lambda events: input_events(client, events), window_file, before, display, config['options'], report)
        deadline = started + args.seconds
        while time.monotonic() < deadline:
            time.sleep(.1)
        if len({item['index'] for item in client.video_frames}) < 60:
            raise AssertionError('真实 H.264 访问单元不足60帧')
        report['frames'] = client.video_frames
        if any(event['kind'] == 6 for event in client.events_log):
            raise AssertionError('压缩数据 sink 冒充平台呈现')
        client.close(); client = None
        host.command('stop')
        second = host.prepare()
        if second['offer']['server_certificate_sha256'] != ready['offer']['server_certificate_sha256']:
            raise AssertionError('重连丢失持久证书')
        client = Client(args.library, store)
        client.configure(config); authorize(host, client, 'reconnect'); client.launch()
        client.call('start', client.handle)
        if not client.frame_ready.wait(10):
            raise AssertionError('第二次连接没有真实访问单元')
        client.close(); client = None
        pids = [p.pid for p in psutil.Process(host.process.pid).children(recursive=True)]
        host.command('stop')
        report['checks']['final_cleanup'] = wait_cleanup(pids, args.base)
        report['checks']['second_connection'] = True
        report['status'] = 'passed'
    except Exception as error:
        report['error'] = str(error)
        raise
    finally:
        if client:
            try:
                client.close()
            except Exception as error:
                report['client_cleanup_error'] = str(error)
        if host:
            try:
                host.close()
            except Exception as error:
                report['host_cleanup_error'] = str(error)
                if host.process.poll() is None:
                    host.process.kill(); host.process.wait(timeout=10)
        if window and window.poll() is None:
            window.terminate(); window.wait(timeout=5)
        log.close()
        if any(k.endswith('_cleanup_error') for k in report):
            report['status'] = 'failed'
        (output / 'protocol-os.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    if report['status'] != 'passed':
        raise RuntimeError('资源回收未完成')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    for name in ('harness', 'install', 'library', 'window', 'output'):
        parser.add_argument('--' + name, required=True, type=Path)
    parser.add_argument('--base', type=int, default=48989)
    parser.add_argument('--seconds', type=int, default=30)
    args = parser.parse_args()
    if os.name != 'nt' or os.environ.get('CI', '').lower() not in ('true', '1'):
        parser.error('只允许 Windows 云端 CI 运行')
    if args.seconds < 30 or not all(getattr(args, k).is_absolute() for k in ('harness', 'install', 'library', 'window', 'output')):
        parser.error('要求绝对路径且运行至少30秒')
    run(args)
