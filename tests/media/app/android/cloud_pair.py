#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""只在 GitHub hosted 双设备执行：驱动共享批准/真实线路并转移夹具坐标/观察证据，不合成媒体或注入远端输入。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
import tarfile
import time
import traceback
import uuid
import xml.etree.ElementTree as ET

from onexus_artifact_audit import redact_tree, secret_leak_count
from formal_evidence import CASE as FORMAL_CASE, source_manifest, validate_archives
from volume_evidence import CASES as VOLUME_CASES, source_manifest as volume_source_manifest
from volume_evidence import validate_archives as validate_volume_archives
from volume_pair import run_pair as run_volume_pair
from pip_evidence import CASES as PIP_CASES, source_manifest as pip_source_manifest
from pip_evidence import validate_archives as validate_pip_archives, junit_passed as pip_passed
from pip_pair import run_pair as run_pip_pair
from pip_network import PipNetwork
from stream_evidence import CASES as STREAM_CASES, source_manifest as stream_source_manifest
from stream_evidence import validate_archives as validate_stream_archives, HOST_TESTS as STREAM_HOST_TESTS, CLIENT_TESTS as STREAM_CLIENT_TESTS, check_test
from stream_pair import run_pair as run_stream_pair
from stream_change_evidence import CASES as CURRENT_STREAM_CASES, HOST_TESTS as CURRENT_HOST_TESTS, CLIENT_TESTS as CURRENT_CLIENT_TESTS
from stream_change_evidence import source_manifest as current_source_manifest, validate_archives as validate_current_archives
from stream_change_pair import run_pair as run_current_pair, validate_options as validate_current_options, STOP_PHASES, REVOKE_STAGES, STREAM_FPS

APP = 'io.github.chenming0v0.oreach.control2.debug'
PREFIX = 'io.github.chenming0v0.oreach.android.media.'
RUNNER = f'{APP}.test/androidx.test.runner.AndroidJUnitRunner'
HOST_CASES = (
    FORMAL_CASE,
    'realThirtySecondCaptureAndInputThenRestart',
    'realThirtySecondViewOnly',
    'deniedConsentNeverBecomesReady',
    'consentStopAndRotation',
    'frameworkProjectionStopRevokesAndReleasesOwner',
    'cancelPermissionWaitRejectsOldSession',
    'consumedApi34ConsentCannotCreateAnotherDisplay',
    *VOLUME_CASES,
    *PIP_CASES,
    *STREAM_CASES,
    *CURRENT_STREAM_CASES,
)
ACCESSIBILITY_COMPONENT = f'{APP}/io.github.chenming0v0.oreach.android.media.host.RemoteAccessibilityService'


def cloud():
    if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted':
        raise SystemExit('本脚本只允许真正 GitHub hosted 云端执行')


def adb(serial, *args, **kwargs):
    return subprocess.run(['adb', '-s', serial, *args], check=True, **kwargs)


def read(serial, name):
    result = subprocess.run(['adb', '-s', serial, 'exec-out', 'run-as', APP, 'cat', f'files/media-fixture/{name}'], capture_output=True)
    try:
        return json.loads(result.stdout) if result.returncode == 0 else None
    except (ValueError, UnicodeError):
        return None


def write(serial, name, document):
    # 只写测试观测文件；字节走 stdin，不能被 shell 解释。
    adb(serial, 'shell', 'run-as', APP, 'sh', '-c', f"'cat > files/media-fixture/{name}.new && mv files/media-fixture/{name}.new files/media-fixture/{name}'",
        input=json.dumps(document).encode(), stdout=subprocess.DEVNULL)


def test(serial, class_name, params, path):
    output = path.open('wb')
    command = ['am', 'instrument', '-w', '-r', '-e', 'class', PREFIX + class_name]
    for key, value in params.items():
        command.extend(['-e', key, value])
    command.append(RUNNER)
    return subprocess.Popen(['adb', '-s', serial, 'shell', shlex.join(command)], stdout=output, stderr=subprocess.STDOUT), output

def passed(path):
    text = path.read_text(errors='replace')
    return 'OK (1 test)' in text and not any(v in text for v in ('FAILURES!!!', 'INSTRUMENTATION_FAILED', 'Process crashed', 'shortMsg='))


def validate_host_result(host_path, *, formal, client_count):
    """先保留host原始失败，再检查成功host应完成的正式双轮合同。"""
    if not passed(host_path):
        raise RuntimeError('HostDeviceHarness 失败；原始 instrumentation 已保留')
    if formal and client_count != 2:
        raise RuntimeError('正式根场景必须完成恰好两次客户端连接')


def _bounds(node):
    match = re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', node.attrib.get('bounds', ''))
    if not match:
        return None
    left, top, right, bottom = (int(value) for value in match.groups())
    return (left + right) // 2, (top + bottom) // 2


def _settings_enabled(serial):
    result = adb(serial, 'shell', 'settings', 'get', 'secure', 'enabled_accessibility_services',
                 capture_output=True, text=True)
    return ACCESSIBILITY_COMPONENT in result.stdout


def _hierarchy(serial, path, deadline):
    # 每次读取独立文件，失败的dump不能复用上一屏的XML。
    remote = f'/sdcard/oreach-accessibility-{uuid.uuid4().hex}.xml'
    record = {'sample': remote.rsplit('/', 1)[-1], 'result': 'pending'}
    root = None
    phase = 'dump'
    try:
        for phase, command in (
            ('dump', ('shell', 'uiautomator', 'dump', '--compressed', remote)),
            ('cat', ('exec-out', 'cat', remote)),
        ):
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                record['result'] = 'deadline'
                return None
            result = adb(serial, *command, capture_output=True, timeout=min(5, remaining))
            record[phase + '_returncode'] = result.returncode
            with path.with_suffix('.commands.txt').open('ab') as log:
                log.write((record['sample'] + ' ' + phase + '\n').encode())
                log.write(result.stdout + result.stderr + b'\n')
        text = result.stdout.decode('utf-8', errors='replace')
        path.write_text(text, encoding='utf-8')
        root = ET.fromstring(text)
        if root.tag != 'hierarchy':
            root = None
            record['result'] = 'invalid_root'
        else:
            record['result'] = 'valid'
    except ET.ParseError:
        record['result'] = 'invalid_xml'
    except subprocess.CalledProcessError as failure:
        record.update(result=phase + '_failed', **{phase + '_returncode': failure.returncode})
        with path.with_suffix('.commands.txt').open('ab') as log:
            log.write((record['sample'] + ' ' + phase + '\n').encode())
            log.write((failure.stdout or b'') + (failure.stderr or b'') + b'\n')
    except subprocess.TimeoutExpired:
        record['result'] = phase + '_timeout'
    finally:
        remaining = deadline - time.monotonic()
        if remaining > 0:
            try:
                adb(serial, 'shell', 'rm', '-f', remote, capture_output=True, timeout=min(2, remaining))
            except (subprocess.SubprocessError, OSError):
                record['cleanup_failed'] = True
        with path.with_suffix('.samples.jsonl').open('a', encoding='utf-8') as log:
            log.write(json.dumps(record) + '\n')
    return root


def _tap_node(serial, node):
    point = _bounds(node)
    if point is None:
        return False
    adb(serial, 'shell', 'input', 'tap', str(point[0]), str(point[1]),
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    return True


def enable_host_accessibility(serial, output):
    """通过系统设置界面启用真实服务；不直接写入 secure settings。"""
    hierarchy_path = output / 'accessibility-settings.xml'
    if not _settings_enabled(serial):
        adb(serial, 'shell', 'am', 'start', '-a', 'android.settings.ACCESSIBILITY_SETTINGS',
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        screen = adb(serial, 'shell', 'wm', 'size', capture_output=True, text=True).stdout
        match = re.search(r'(\d+)x(\d+)', screen)
        width, height = (int(match.group(1)), int(match.group(2))) if match else (1080, 1920)
        deadline = time.monotonic() + 30
        service_open = False
        while time.monotonic() < deadline:
            root = _hierarchy(serial, hierarchy_path, deadline)
            if root is None:
                time.sleep(min(0.5, max(0, deadline - time.monotonic())))
                continue
            service_node = next((node for node in root.iter()
                if ('远程输入' in (node.attrib.get('text', '') + node.attrib.get('content-desc', '')) or
                    ('oreach' in (node.attrib.get('text', '') + node.attrib.get('content-desc', '')).casefold() and
                     'input' in (node.attrib.get('text', '') + node.attrib.get('content-desc', '')).casefold()))), None)
            if service_node is not None and _tap_node(serial, service_node):
                service_open = True
                break
            adb(serial, 'shell', 'input', 'swipe', str(width // 2), str(height * 4 // 5),
                str(width // 2), str(height // 3), '350', stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            time.sleep(0.5)
        if not service_open:
            raise RuntimeError('Android 系统无障碍设置中找不到 Oreach 远程输入服务')

        switch_clicked = False
        allow_clicked = False
        deadline = time.monotonic() + 30
        while time.monotonic() < deadline and not _settings_enabled(serial):
            root = _hierarchy(serial, hierarchy_path, deadline)
            if root is None:
                time.sleep(min(0.5, max(0, deadline - time.monotonic())))
                continue
            switches = [node for node in root.iter()
                if node.attrib.get('class', '').endswith(('Switch', 'SwitchCompat')) or
                   node.attrib.get('checkable') == 'true']
            if switches and switches[0].attrib.get('checked') != 'true' and not switch_clicked:
                if _tap_node(serial, switches[0]):
                    switch_clicked = True
                    time.sleep(0.5)
                    continue
            allow_labels = {'allow', 'allow service', 'use service', 'turn on', '允许', '启用', '确定', 'ok'}
            allow_node = next((node for node in root.iter() if node.attrib.get('bounds') and
                (node.attrib.get('text', '').strip().casefold() in allow_labels or
                 node.attrib.get('content-desc', '').strip().casefold() in allow_labels)), None)
            if allow_node is not None and not allow_clicked and _tap_node(serial, allow_node):
                allow_clicked = True
                time.sleep(0.5)
                continue
            time.sleep(0.5)
        if not _settings_enabled(serial):
            raise RuntimeError('未能通过 Android 系统设置启用 Oreach 远程输入服务')

    adb(serial, 'shell', 'input', 'keyevent', 'KEYCODE_BACK',
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    (output / 'accessibility-setup.json').write_text(json.dumps({
        'method': 'android_accessibility_settings_ui',
        'component': ACCESSIBILITY_COMPONENT,
        'enabled_accessibility_services_contains_component': True,
        'host_instrumentation_must_confirm_input_service': True,
    }, indent=2) + '\n', encoding='utf-8')


def _archive_members(path):
    try:
        with tarfile.open(path, 'r:*') as archive:
            return {member.name.removeprefix('./') for member in archive.getmembers() if member.isfile()}
    except (OSError, tarfile.TarError):
        return set()

def _redact_tree(root, values):
    return redact_tree(root, values)


def ensure_devices_ready(args):
    # 每轮业务开始前检查系统交互；失败沿原有收集和终态路径报告。
    helper = Path(__file__).resolve().parents[4] / 'scripts/media/android_device_readiness.py'
    for role, serial in [('host', args.host), ('client', args.client)]:
        subprocess.run([
            sys.executable, '-B', str(helper), '--serial', serial, '--phase', 'pre-case',
            '--label', f'{args.case}/audio-{str(args.audio).lower()}/{role}', '--timeout', '90',
            '--output', str(args.output / 'readiness' / role),
        ], check=True)


def main():
    cloud()
    parser = argparse.ArgumentParser()
    parser.add_argument('--host', required=True)
    parser.add_argument('--client', required=True)
    parser.add_argument('--app-apk', type=Path, required=True)
    parser.add_argument('--test-apk', type=Path, required=True)
    parser.add_argument('--advertise-ip', default=os.environ.get('OREACH_MEDIA_ADVERTISE_IP', '10.0.2.2'))
    parser.add_argument('--control-url', default=os.environ.get('OREACH_MEDIA_CONTROL_URL'))
    parser.add_argument('--control-pin', default=os.environ.get('CONTROL_PIN'))
    parser.add_argument('--control-user', default=os.environ.get('CONTROL_USER'))
    parser.add_argument('--host-port', type=int, default=48751)
    parser.add_argument('--client-port', type=int, default=48752)
    parser.add_argument('--case', choices=HOST_CASES, default='realThirtySecondCaptureAndInputThenRestart')
    parser.add_argument('--audio', action='store_true')
    parser.add_argument('--stop-phase', choices=STOP_PHASES, default='awaiting_receipts')
    parser.add_argument('--revoke-stage', choices=REVOKE_STAGES, default='input_paused')
    parser.add_argument('--stream-fps', type=int, choices=STREAM_FPS, default=30)
    parser.add_argument('--view-only', action='store_true')
    parser.add_argument('--enable-host-accessibility', action='store_true')
    parser.add_argument('--output', type=Path, default=Path('build/media-evidence/app-android'))
    args = parser.parse_args()
    password = os.environ.get('OREACH_MEDIA_TEST_PASSWORD')
    required = {
        'OREACH_MEDIA_TEST_PASSWORD': password,
        'CONTROL_PIN': args.control_pin,
        'CONTROL_USER': args.control_user,
        'OREACH_MEDIA_CONTROL_URL': args.control_url,
    }
    missing = [name for name, value in required.items() if not value]
    if missing:
        raise SystemExit('缺少真实双端 hosted 配置：' + ', '.join(missing))
    if args.host == args.client or args.host_port == args.client_port:
        parser.error('host/client serial 与端口必须分别唯一')
    if not args.control_url.startswith('https://'):
        parser.error('双端控制面必须使用 HTTPS')
    if args.case in VOLUME_CASES:
        if (args.audio, args.view_only) != VOLUME_CASES[args.case]:
            parser.error('音量场景的 --audio/--view-only 必须与 case 一致')
    elif args.case in PIP_CASES:
        if not args.audio or args.view_only != (PIP_CASES[args.case] == 'watch'):
            parser.error('PiP 两轮都需要真实音频；watch 使用本地仅观看选择')
    elif args.case in CURRENT_STREAM_CASES:
        try:
            validate_current_options(args)
        except ValueError as failure:
            parser.error(str(failure))
    elif args.case in STREAM_CASES:
        if args.view_only or (args.case == 'realStreamConfigurationStop' and args.audio):
            parser.error('配置系统停止使用muted；正式双轮要求真实输入')
    elif args.audio and args.case != 'realThirtySecondCaptureAndInputThenRestart':
        parser.error('--audio 只用于真实双端播放捕获用例')
    shared_params = {"controlUrl": args.control_url, "controlPin": args.control_pin, "controlUser": args.control_user, "controlPassword": password, "advertiseIp": args.advertise_ip}
    args.output.mkdir(parents=True, exist_ok=True)
    processes, instrumentation, streams, recordings, redirects, clients = [], [], [], [], [], []
    client_attempts = []
    formal_validation = None
    volume_source = volume_validation = None
    pip_source = pip_validation = pip_network = None
    stream_source = stream_validation = None
    current_source = current_validation = None
    collection_codes = {}
    collection_errors = []
    run_error = None
    traceback_path = args.output / 'cloud-pair-traceback.txt'
    try:
        if args.case in CURRENT_STREAM_CASES:
            current_source = current_source_manifest(Path(__file__).resolve().parents[4], os.environ, args.app_apk, args.test_apk)
            (args.output / 'current-stream-source.json').write_text(json.dumps(current_source, indent=2) + '\n', encoding='utf-8')
        if args.case in STREAM_CASES:
            stream_source = stream_source_manifest(Path(__file__).resolve().parents[4], os.environ, args.app_apk, args.test_apk)
            (args.output / 'stream-source.json').write_text(json.dumps(stream_source, indent=2) + '\n', encoding='utf-8')
        ensure_devices_ready(args)
        if args.case in VOLUME_CASES:
            volume_source = volume_source_manifest(Path(__file__).resolve().parents[4], os.environ, args.app_apk, args.test_apk)
            (args.output / 'volume-source.json').write_text(json.dumps(volume_source, indent=2) + '\n', encoding='utf-8')
        if args.case in PIP_CASES:
            pip_source = pip_source_manifest(Path(__file__).resolve().parents[4], os.environ, args.app_apk, args.test_apk)
            (args.output / 'pip-source.json').write_text(json.dumps(pip_source, indent=2) + '\n', encoding='utf-8')
        if args.case == FORMAL_CASE:
            manifest = source_manifest(Path(__file__).resolve().parents[4], os.environ['GITHUB_SHA'], args.app_apk, args.test_apk)
            (args.output / 'formal-source.json').write_text(json.dumps(manifest, indent=2) + '\n', encoding='utf-8')
        for role, serial in [('host', args.host), ('client', args.client)]:
            adb(serial, 'install', '-r', str(args.app_apk))
            adb(serial, 'install', '-r', str(args.test_apk))
            with (args.output / f'{role}-device.txt').open('wb') as log:
                adb(serial, 'shell', 'getprop', stdout=log)
            proc, output = test(serial, 'app.MediaClientUserPathTest#identity', {}, args.output / f'{role}-identity-test.txt')
            processes.append(proc); instrumentation.append((f'{role}-identity', proc)); streams.append(output)
            proc.wait(timeout=45); output.close()
            if args.case in (*STREAM_CASES, *CURRENT_STREAM_CASES):
                check_test(args.output / f'{role}-identity-test.txt', 'app.MediaClientUserPathTest#identity', proc.returncode)
            if not passed(args.output / f'{role}-identity-test.txt'):
                raise RuntimeError('真实引擎身份读取失败')
        if args.case in PIP_CASES:
            pip_network = PipNetwork(args, adb, APP)
            pip_network.prepare()
        if args.enable_host_accessibility:
            enable_host_accessibility(args.host, args.output)
        for role, serial in [('host', args.host), ('client', args.client)]:
            log = (args.output / f'{role}-screenrecord.txt').open('wb')
            record = subprocess.Popen(['adb', '-s', serial, 'shell',
                'screenrecord --time-limit 180 /sdcard/oreach-media-75.mp4 & echo $! > /data/local/tmp/oreach-media-75.pid; wait'],
                stdout=log, stderr=subprocess.STDOUT)
            recordings.append((role, record)); streams.append(log)
        host_identity, client_identity = read(args.host, 'identity.json'), read(args.client, 'identity.json')
        if not host_identity or not client_identity:
            raise RuntimeError('缺少真实两端身份')
        if args.advertise_ip == '10.0.2.2':
            endpoints = [(args.host, args.host_port)]
            if args.case not in PIP_CASES:
                endpoints.append((args.client, args.client_port))
            for serial, port in endpoints:
                adb(serial, 'emu', 'redir', 'add', f'udp:{port}:{port}', stdout=subprocess.DEVNULL)
                redirects.append((serial, port))
        if args.case in VOLUME_CASES:
            def launch(serial, method, params, label, path):
                proc, output = test(serial, method, params, path)
                processes.append(proc); instrumentation.append((label, proc)); streams.append(output)
                if label == 'client-0':
                    clients.append((proc, path))
                return proc
            run_volume_pair(args, shared_params, host_identity, client_identity, volume_source,
                launch=launch, read=read, write=write, passed=passed, attempts=client_attempts)
        elif args.case in PIP_CASES:
            def launch_pip(serial, method, params, label, path):
                proc, output = test(serial, method, params, path)
                processes.append(proc); instrumentation.append((label, proc)); streams.append(output)
                if label == 'client-0':
                    clients.append((proc, path))
                return proc
            run_pip_pair(args, shared_params, host_identity, client_identity, pip_source,
                launch=launch_pip, read=read, write=write, passed=pip_passed, attempts=client_attempts, network=pip_network)
        elif args.case in (*STREAM_CASES, *CURRENT_STREAM_CASES):
            def launch_stream(serial, method, params, label, path):
                proc, output = test(serial, method, params, path)
                processes.append(proc); instrumentation.append((label, proc)); streams.append(output)
                if label.startswith('client-'):
                    clients.append((proc, path))
                return proc
            runner, source = (run_current_pair, current_source) if args.case in CURRENT_STREAM_CASES else (run_stream_pair, stream_source)
            runner(args, shared_params, host_identity, client_identity, source,
                launch=launch_stream, read=read, write=write, attempts=client_attempts)
        else:
            old = read(args.host, 'request-ready.json')
            previous = old.get('attempt') if old else None
            params = dict(shared_params, hostHarness=PREFIX + 'app.ProductionHostDeviceHarness', mediaPeerKey=client_identity['public_key'],
                          bindAddress=f'0.0.0.0:{args.host_port}', audio=str(args.audio).lower())
            host_case = 'app.FormalMediaHostTest#' + FORMAL_CASE if args.case == FORMAL_CASE else 'host.HostSystemTests#' + args.case
            host, output = test(args.host, host_case, params, args.output / 'host-instrumentation.txt')
            processes.append(host); instrumentation.append(('host-system', host)); streams.append(output)
            deadline = time.monotonic() + (420 if args.case == FORMAL_CASE else 240)
            while host.poll() is None:
                if time.monotonic() >= deadline:
                    raise TimeoutError('双设备媒体验收超时')
                request = read(args.host, 'request-ready.json')
                if request and request['attempt'] != previous:
                    previous = request['attempt']
                    if clients:
                        clients[-1][0].wait(timeout=15)
                    client_attempts.append(previous)
                    peer_case = 'app.FormalMediaClientTest#realPhoneAppClient' if args.case == FORMAL_CASE else 'app.MediaPeerFaultPathTest#realPeer'
                    if not clients and args.case in ('realThirtySecondCaptureAndInputThenRestart', 'realThirtySecondViewOnly'):
                        peer_case = 'app.MediaClientUserPathTest#realClientUserPath'
                    path = args.output / f'client-{len(clients)}-instrumentation.txt'
                    peer, output = test(args.client, peer_case, dict(shared_params, mediaPeerKey=host_identity['public_key'],
                        mediaTarget=request['device_id'], attempt=previous, audio=str(args.audio).lower(),
                        bindAddress=f'0.0.0.0:{args.client_port}', viewOnly=str(args.view_only).lower(),
                        expectNoMedia=str(args.case in ('deniedConsentNeverBecomesReady', 'cancelPermissionWaitRejectsOldSession')).lower()), path)
                    processes.append(peer); instrumentation.append((f'client-{len(clients)}', peer)); streams.append(output); clients.append((peer, path))
                if previous:
                    host_documents = ['fixture.json', 'peer-command.json']
                    client_documents = ['client-observation.json', 'peer-observation.json']
                    if args.case == FORMAL_CASE:
                        host_documents.append('formal-probe-response.json')
                        client_documents.append('formal-probe-request.json')
                    for source, destination, names in [(args.host, args.client, host_documents),
                                                       (args.client, args.host, client_documents)]:
                        for name in names:
                            document = read(source, name)
                            if document and document.get('attempt') == previous:
                                write(destination, name, document)
                time.sleep(0.2)
            host_path = args.output / 'host-instrumentation.txt'
            validate_host_result(host_path, formal=args.case == FORMAL_CASE, client_count=len(clients))
            for proc, path in clients:
                proc.wait(timeout=20)
                if not passed(path):
                    raise RuntimeError('真实客户端用例失败；原始 instrumentation 已保留')
    except Exception as exc:
        run_error = f'{type(exc).__name__}: {exc}'
        traceback_path.write_text(traceback.format_exc(), encoding='utf-8')
    finally:
        for proc in processes:
            if proc.poll() is None:
                try:
                    proc.terminate()
                except OSError:
                    pass
        for name, proc in instrumentation:
            try:
                proc.wait(timeout=5)
                collection_codes[f'instrumentation_{name}'] = proc.returncode
            except subprocess.TimeoutExpired:
                collection_codes[f'instrumentation_{name}'] = -1
                collection_errors.append(f'instrumentation process did not exit: {name}')
        for role, serial in [('host', args.host), ('client', args.client)]:
            try:
                result = subprocess.run(['adb', '-s', serial, 'shell', 'kill -2 $(cat /data/local/tmp/oreach-media-75.pid)'],
                    stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=15)
                collection_codes[f'{role}_screenrecord_stop'] = result.returncode
            except Exception as exc:
                collection_codes[f'{role}_screenrecord_stop'] = -1
                collection_errors.append(f'{role} screenrecord stop: {type(exc).__name__}')
        for role, record in recordings:
            try:
                record.wait(timeout=10)
            except subprocess.TimeoutExpired:
                record.terminate()
                try:
                    record.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    collection_errors.append(f'{role} screenrecord process did not stop')
            collection_codes[f'{role}_screenrecord'] = record.returncode if record.returncode is not None else -1
        for output in streams:
            output.close()
        if pip_network is not None:
            try:
                collection_errors.extend(pip_network.close())
            except Exception as exc:
                collection_errors.append(f'PiP network cleanup: {type(exc).__name__}: {exc}')
        for serial, port in redirects:
            try:
                result = subprocess.run(['adb', '-s', serial, 'emu', 'redir', 'del', f'udp:{port}'],
                    stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=15)
                collection_codes[f'{serial}_redir_{port}_cleanup'] = result.returncode
                if result.returncode != 0:
                    collection_errors.append(f'{serial} UDP redirect cleanup failed')
            except Exception as exc:
                collection_codes[f'{serial}_redir_{port}_cleanup'] = -1
                collection_errors.append(f'{serial} UDP redirect cleanup: {type(exc).__name__}')
        for role, serial in [('host', args.host), ('client', args.client)]:
            screen_path = args.output / f'{role}-screen.mp4'
            with (args.output / f'{role}-screen-pull.stdout.txt').open('wb') as stdout, \
                 (args.output / f'{role}-screen-pull.stderr.txt').open('wb') as stderr:
                try:
                    result = subprocess.run(['adb', '-s', serial, 'pull', '/sdcard/oreach-media-75.mp4', str(screen_path)],
                        stdout=stdout, stderr=stderr, timeout=30)
                    collection_codes[f'{role}_screen_pull'] = result.returncode
                except Exception as exc:
                    collection_codes[f'{role}_screen_pull'] = -1
                    collection_errors.append(f'{role} screen pull: {type(exc).__name__}')
            with (args.output / f'{role}-logcat.txt').open('wb') as stdout, \
                 (args.output / f'{role}-logcat.stderr.txt').open('wb') as stderr:
                try:
                    result = subprocess.run(['adb', '-s', serial, 'logcat', '-d'], stdout=stdout, stderr=stderr, timeout=30)
                    collection_codes[f'{role}_logcat'] = result.returncode
                except Exception as exc:
                    collection_codes[f'{role}_logcat'] = -1
                    collection_errors.append(f'{role} logcat: {type(exc).__name__}')
            archive_path = args.output / f'{role}-files.tar'
            with archive_path.open('wb') as stdout, (args.output / f'{role}-files.stderr.txt').open('wb') as stderr:
                try:
                    result = subprocess.run(['adb', '-s', serial, 'exec-out', 'run-as', APP, 'tar', '-cf', '-',
                        'files/media-evidence', 'files/media-fixture'], stdout=stdout, stderr=stderr, timeout=30)
                    collection_codes[f'{role}_app_files'] = result.returncode
                except Exception as exc:
                    collection_codes[f'{role}_app_files'] = -1
                    collection_errors.append(f'{role} app files: {type(exc).__name__}')

        required_nonempty_files = (
            'host-device.txt', 'client-device.txt', 'host-instrumentation.txt',
            'host-screen.mp4', 'client-screen.mp4', 'host-logcat.txt', 'client-logcat.txt',
            'host-files.tar', 'client-files.tar',
        )
        for name in required_nonempty_files:
            path = args.output / name
            if not path.is_file() or path.stat().st_size == 0:
                collection_errors.append(f'required evidence missing or empty: {name}')
        for name in ('host-screenrecord.txt', 'client-screenrecord.txt'):
            if not (args.output / name).is_file():
                collection_errors.append(f'required screenrecord log missing: {name}')
        if not list(args.output.glob('client-*-instrumentation.txt')):
            collection_errors.append('client instrumentation output missing')
        for key, code in collection_codes.items():
            if code != 0:
                collection_errors.append(f'collection command failed: {key}')

        host_members = _archive_members(args.output / 'host-files.tar')
        client_members = _archive_members(args.output / 'client-files.tar')
        required_members = []
        if args.case == 'realThirtySecondCaptureAndInputThenRestart':
            required_members.extend([
                ('host', 'files/media-evidence/app/host-statistics.json'),
                ('client', 'files/media-evidence/app/client-observation.json'),
                ('client', 'files/media-evidence/app/client-0.png'),
            ])
            if not args.audio:
                required_members.append(('host', 'files/media-evidence/app/record-audio-revoke.txt'))
        elif args.case == 'consentStopAndRotation':
            required_members.extend([
                ('host', 'files/media-evidence/app/display-resize.json'),
                ('client', 'files/media-evidence/app/input_after_rotation.png'),
            ])
        elif args.case == 'frameworkProjectionStopRevokesAndReleasesOwner':
            required_members.append(('host', 'files/media-evidence/app/framework-stop.json'))
        elif args.case == 'deniedConsentNeverBecomesReady':
            required_members.append(('host', 'files/media-evidence/app/projection-dialog.png'))
        elif args.case == 'cancelPermissionWaitRejectsOldSession':
            required_members.extend([
                ('host', 'files/media-evidence/app/permission-cancel.json'),
                ('host', 'files/media-evidence/app/projection-dialog.png'),
            ])
        for role, member in required_members:
            members = host_members if role == 'host' else client_members
            if member not in members:
                collection_errors.append(f'required {role} app evidence missing: {member}')

        host_path = args.output / 'host-instrumentation.txt'
        client_paths = sorted(args.output.glob('client-*-instrumentation.txt'))
        if not host_path.is_file() or not passed(host_path):
            collection_errors.append('host instrumentation did not report one passing JUnit test')
        for path in client_paths:
            if not passed(path):
                collection_errors.append(f'client instrumentation did not pass: {path.name}')
        if args.case == FORMAL_CASE:
            try:
                if len(client_paths) != 2 or not (args.output / 'formal-source.json').is_file():
                    raise ValueError('正式场景缺少精确两份客户端 instrumentation 或来源记录')
                formal_validation = validate_archives(args.output / 'host-files.tar', args.output / 'client-files.tar', client_attempts)
            except (OSError, ValueError, KeyError, TypeError, IndexError, tarfile.TarError) as exc:
                formal_validation = {'root': 'PhoneApp', 'status': 'failed', 'error': str(exc)}
                collection_errors.append('formal evidence validation: ' + str(exc))
            (args.output / 'formal-validation.json').write_text(json.dumps(formal_validation, indent=2) + '\n', encoding='utf-8')
        if args.case in VOLUME_CASES:
            try:
                if len(client_paths) != 1 or not (args.output / 'volume-source.json').is_file():
                    raise ValueError('音量场景缺少精确一份客户端 instrumentation 或来源记录')
                volume_validation = validate_volume_archives(args.output / 'host-files.tar', args.output / 'client-files.tar',
                    client_attempts, case=args.case, source=volume_source)
            except (OSError, ValueError, KeyError, TypeError, IndexError, tarfile.TarError) as exc:
                volume_validation = {'root': 'PhoneApp', 'status': 'failed', 'error': str(exc)}
                collection_errors.append('volume evidence validation: ' + str(exc))
            (args.output / 'volume-validation.json').write_text(json.dumps(volume_validation, indent=2) + '\n', encoding='utf-8')
        if args.case in PIP_CASES:
            try:
                if len(client_paths) != 1 or pip_source is None or pip_network is None:
                    raise ValueError('PiP 场景缺少精确一份客户端 instrumentation、来源或网络记录')
                pip_validation = validate_pip_archives(args.output / 'host-files.tar', args.output / 'client-files.tar',
                    client_attempts, case=args.case, source=pip_source, network=pip_network.document)
            except (OSError, ValueError, KeyError, TypeError, IndexError, tarfile.TarError) as exc:
                pip_validation = {'activity': 'MainActivity', 'status': 'failed', 'error': str(exc)}
                collection_errors.append('PiP evidence validation: ' + str(exc))
            (args.output / 'pip-validation.json').write_text(json.dumps(pip_validation, indent=2) + '\n', encoding='utf-8')
        if args.case in STREAM_CASES:
            try:
                if stream_source is None:
                    raise ValueError('配置场景缺少源码/APK/JNI记录')
                check_test(host_path, STREAM_HOST_TESTS[args.case], collection_codes.get('instrumentation_host-system'))
                for index, path in enumerate(client_paths):
                    check_test(path, STREAM_CLIENT_TESTS[args.case], collection_codes.get(f'instrumentation_client-{index}'))
                stream_validation = validate_stream_archives(args.output / 'host-files.tar', args.output / 'client-files.tar',
                    client_attempts, case=args.case, source=stream_source, audio=args.audio,
                    native_log=(args.output / 'host-logcat.txt').read_text(errors='replace'))
            except (OSError, ValueError, KeyError, TypeError, IndexError, tarfile.TarError) as exc:
                stream_validation = {'status': 'failed', 'error': str(exc)}
                collection_errors.append('stream configuration evidence: ' + str(exc))
            (args.output / 'stream-validation.json').write_text(json.dumps(stream_validation, indent=2) + '\n', encoding='utf-8')
        if args.case in CURRENT_STREAM_CASES:
            try:
                if current_source is None or len(client_paths) != 1:
                    raise ValueError('同批准场景缺少精确一个客户端或源码/APK/JNI记录')
                for role in ('host', 'client'):
                    check_test(args.output / f'{role}-identity-test.txt', 'app.MediaClientUserPathTest#identity',
                        collection_codes.get(f'instrumentation_{role}-identity'))
                check_test(host_path, CURRENT_HOST_TESTS[args.case], collection_codes.get('instrumentation_host-system'))
                check_test(client_paths[0], CURRENT_CLIENT_TESTS[args.case], collection_codes.get('instrumentation_client-0'))
                current_validation = validate_current_archives(args.output / 'host-files.tar', args.output / 'client-files.tar',
                    client_attempts, case=args.case, source=current_source, audio=args.audio,
                    native_log=(args.output / 'host-logcat.txt').read_text(errors='replace'),
                    stop_phase=args.stop_phase, revoke_stage=args.revoke_stage, stream_fps=args.stream_fps)
            except (OSError, ValueError, KeyError, TypeError, IndexError, StopIteration, tarfile.TarError) as exc:
                current_validation = {'status': 'failed', 'error': str(exc)}
                collection_errors.append('current stream evidence: ' + str(exc))
            (args.output / 'current-stream-validation.json').write_text(json.dumps(current_validation, indent=2) + '\n', encoding='utf-8')
        secrets = [password, args.control_pin, args.control_user, args.control_url]
        redaction = _redact_tree(args.output, secrets)
        if redaction['modified_binary_files']:
            collection_errors.append('a secret value was found in binary evidence')
        if secret_leak_count(args.output, secrets):
            collection_errors.append('artifact secret scan found residual values')
        status = {
            'schema_version': 1,
            'status': 'passed' if run_error is None and not collection_errors else 'failed',
            'case': args.case,
            'formal_validation': formal_validation,
            'volume_validation': volume_validation,
            'pip_validation': pip_validation,
            'stream_validation': stream_validation,
            'current_stream_validation': current_validation,
            'current_stream_options': {'stop_phase': args.stop_phase, 'revoke_stage': args.revoke_stage, 'stream_fps': args.stream_fps},
            'view_only': args.view_only,
            'client_attempts': client_attempts,
            'audio_requested': args.audio,
            'api_requirement': '34+',
            'host_serial': args.host,
            'client_serial': args.client,
            'host_instrumentation': 'passed' if host_path.is_file() and passed(host_path) else 'failed_or_missing',
            'client_instrumentation_files': [path.name for path in client_paths],
            'collection_exit_codes': collection_codes,
            'required_app_evidence': [f'{role}:{member}' for role, member in required_members],
            'test_error': run_error,
            'collection_errors': collection_errors,
            'secret_values_redacted_before_hashing': not secret_leak_count(args.output, secrets),
            'secret_redacted_file_count': redaction['redacted_files'],
        }
        (args.output / 'run-status.json').write_text(json.dumps(status, indent=2, ensure_ascii=False) + '\n', encoding='utf-8')
        final_redaction = _redact_tree(args.output, secrets)
        if final_redaction['modified_binary_files'] or secret_leak_count(args.output, secrets):
            collection_errors.append('final artifact secret scan failed')
            status['status'] = 'failed'
            status['secret_values_redacted_before_hashing'] = False
            status['collection_errors'] = collection_errors
            (args.output / 'run-status.json').write_text(
                json.dumps(status, indent=2, ensure_ascii=False) + '\n', encoding='utf-8'
            )
            _redact_tree(args.output, secrets)
        (args.output / 'SHA256SUMS').write_text(''.join(
            f'{hashlib.sha256(path.read_bytes()).hexdigest()}  {path.name}\n'
            for path in sorted(args.output.iterdir()) if path.is_file() and path.name != 'SHA256SUMS'), encoding='utf-8')
    # keep system test failures and evidence collection failures fail-closed after evidence is sealed
    return 1 if run_error is not None or collection_errors else 0


if __name__ == '__main__':
    raise SystemExit(main())
