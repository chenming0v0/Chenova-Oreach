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
from verify_os_evidence import verify

CLIENT_ID = 'a183fae159bd0123'


def pin_request(attempt, pin):
    return dict(schema_version=1, media_id=1, generation=1, attempt_id=attempt, pin=pin)


def pair(client, pin, attempt):
    client.json_call('pair', dict(schema_version=1, attempt=dict(media_id=9, generation=1, attempt_id=attempt),
                                 client_unique_id=CLIENT_ID, client_name='Oreach OS harness', pin=pin))


def completed(host, attempt, success):
    failure = None if success else dict(code='pairing_failed', stage='pairing', detail='公共 client 上游挑战校验失败', retryable=True, upstream_code=None)
    host.command('completed', message=dict(schema_version=1, session_id='local-os-harness', media_id=2, generation=1,
                                           attempt_id=attempt, payload=dict(kind='completed', success=success, error=failure)))


def arm(host, attempt, pin):
    host.command('bind_local')
    start = time.monotonic()
    host.command('arm', attempt_id=attempt, request=dict(client_unique_id=CLIENT_ID, client_name='Oreach OS harness', pin=pin))
    elapsed = (time.monotonic() - start) * 1000
    if elapsed >= 1000:
        raise AssertionError('arm 等待了上游请求或未及时返回')
    return elapsed


def input_events(client, events):
    raw, body = data(json.dumps(dict(schema_version=1, media_id=9, generation=1, events=events)).encode())
    count = U32()
    client.call('input', client.handle, C.byref(body), C.byref(count))
    if count.value != len(events):
        raise AssertionError('输入批次未完整接受')


def window_snapshot(path, predicate=lambda _: True, timeout=10):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        try:
            value = json.loads(path.read_text(encoding='utf-8'))
            if predicate(value):
                return value
        except (FileNotFoundError, PermissionError, json.JSONDecodeError):
            pass
        time.sleep(.05)
    raise TimeoutError('真实 OS 窗口未产生预期证据')


def run(args):
    import psutil
    output = args.output
    output.mkdir(parents=True, exist_ok=False)
    state = output / '私有 host 状态'
    state.mkdir()
    report = dict(scope='host_protocol_and_os_input', presented_frames=0, status='failed', checks={})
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
        report['checks']['arm_before_getservercert_ms'] = arm(host, 'wrong-pin', '2718')
        host.command('pin', request=pin_request('wrong-pin', '2718'))
        try:
            pair(client, '3141', 'wrong-pin')
            raise AssertionError('错误 PIN 完成了配对')
        except NativeError as error:
            if error.code != -16:
                raise
            report['checks']['wrong_pin'] = dict(code=error.code, stage=error.stage, upstream=error.upstream)
        if 'gamestream/v1/test-peer/server_certificate_der' in store:
            raise AssertionError('错误 PIN 保存了服务器证书')
        completed(host, 'wrong-pin', False)
        client.close(); client = None
        host.command('wait_ready')
        # 发真实 getservercert，但不提交 PIN；等待 host 确认无换行提示再取消。
        client = Client(args.library, store); client.configure(config)
        arm(host, 'cancel-prompt', '2718')
        with ThreadPoolExecutor(max_workers=1) as executor:
            pending = executor.submit(pair, client, '2718', 'cancel-prompt')
            deadline = time.monotonic() + 10
            while True:
                snapshot = host.command('snapshot')['result']['diagnostics']
                if snapshot['prompt_count'] == 1:
                    break
                if time.monotonic() > deadline:
                    raise TimeoutError('真实 getservercert 未触发 PIN 提示')
                time.sleep(.05)
            old_pid = snapshot['pid']
            host.command('cancel_pairing', attempt_id='cancel-prompt')
            try:
                pending.result(timeout=10)
                raise AssertionError('取消后旧配对意外成功')
            except NativeError:
                pass
        client.close(); client = None
        host.command('wait_ready')
        report['checks']['cancel_real_prompt'] = wait_cleanup([old_pid], args.base)
        client = Client(args.library, store)
        client.configure(config)
        arm(host, 'correct-pin', '3141')
        host.command('pin', request=pin_request('correct-pin', '3141'))
        pair(client, '3141', 'correct-pin')
        completed(host, 'correct-pin', True)
        certificate = store['gamestream/v1/test-peer/server_certificate_der']
        if hashlib.sha256(certificate).hexdigest() != config['offer']['server_certificate_sha256']:
            raise AssertionError('已验证证书指纹不匹配')
        apps = [item for item in client.list_apps() if item['app_name'] == 'Desktop']
        if len(apps) != 1 or not apps[0]['app_id']:
            raise AssertionError('真实 applist 没有唯一 Desktop')
        report['checks']['actual_application'] = apps[0]
        client.close(); client = None
        window_file = output / 'window-current.json'
        window = subprocess.Popen([str(args.window), str(window_file)])
        before = window_snapshot(window_file, lambda v: v['frame'] >= 3)
        display = ready['offer']['display']
        client = Client(args.library, store, output / 'received.h264')
        client.configure(config)
        pair(client, '0000', 'restore-paired-identity')
        client.launch()
        started = time.monotonic()
        client.call('start', client.handle)
        if not client.frame_ready.wait(10):
            raise AssertionError('未收到真实 H.264 访问单元')
        report['first_access_unit_ms'] = (time.monotonic() - started) * 1000
        def point(rect):
            x, y = (rect['left'] + rect['right']) / 2, (rect['top'] + rect['bottom']) / 2
            nx, ny = (x - display['x']) / (display['width'] - 1), (y - display['y']) / (display['height'] - 1)
            if not (0 <= nx <= 1 and 0 <= ny <= 1):
                raise AssertionError('测试窗口不在选定显示器，请由 runner 将其移入')
            return dict(kind='mouse_absolute', x=nx, y=ny, reference_width=display['width'], reference_height=display['height'])
        def click(rect):
            input_events(client, [point(rect), dict(kind='mouse_button', button='left', action='down'), dict(kind='mouse_button', button='left', action='up')])
            time.sleep(.2)
        input_events(client, [dict(kind='mouse_relative', dx=6, dy=3)])
        click(before['button_screen_rect'])
        click(before['text_screen_rect'])
        expected = '云端输入-' + before['nonce'][:8]
        input_events(client, [dict(kind='wheel', horizontal=120, vertical=120),
                              dict(kind='key', virtual_key=0x10, action='down', modifiers=1, extended=False, non_normalized=False),
                              dict(kind='key', virtual_key=0x10, action='up', modifiers=0, extended=False, non_normalized=False),
                              dict(kind='utf8_text', text=expected), dict(kind='release_all')])
        after = window_snapshot(window_file, lambda v: expected in v['text'] and v['key_up'] > before['key_up'])
        report['checks']['os_input'] = verify(before, after, expected)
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
        client.configure(config); pair(client, '0000', 'reconnect'); client.launch()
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
