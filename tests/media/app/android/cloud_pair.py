#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""只在 GitHub hosted 双设备执行：驱动共享批准/真实线路并转移夹具坐标/观察证据，不合成媒体或注入远端输入。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import shlex
import time

APP = 'io.github.chenming0v0.oreach.control2.debug'
PREFIX = 'io.github.chenming0v0.oreach.android.media.'
RUNNER = f'{APP}.test/androidx.test.runner.AndroidJUnitRunner'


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


def main():
    cloud()
    parser = argparse.ArgumentParser()
    parser.add_argument('--host', required=True)
    parser.add_argument('--client', required=True)
    parser.add_argument('--app-apk', type=Path, required=True)
    parser.add_argument('--test-apk', type=Path, required=True)
    parser.add_argument('--advertise-ip', required=True)
    parser.add_argument('--control-url', required=True)
    parser.add_argument('--control-pin', required=True)
    parser.add_argument('--control-user', required=True)
    parser.add_argument('--host-port', type=int, default=48751)
    parser.add_argument('--client-port', type=int, default=48752)
    parser.add_argument('--case', default='realThirtySecondCaptureAndInputThenRestart')
    parser.add_argument('--audio', action='store_true')
    parser.add_argument('--view-only', action='store_true')
    parser.add_argument('--output', type=Path, default=Path('build/media-evidence/app-android'))
    args = parser.parse_args()
    assert args.host != args.client and args.host_port != args.client_port
    password = os.environ.get("OREACH_MEDIA_TEST_PASSWORD")
    assert password, "需要预先创建的云端临时账号密码 OREACH_MEDIA_TEST_PASSWORD"
    shared_params = {"controlUrl": args.control_url, "controlPin": args.control_pin, "controlUser": args.control_user, "controlPassword": password, "advertiseIp": args.advertise_ip}
    args.output.mkdir(parents=True, exist_ok=True)
    processes, streams, recordings, redirects = [], [], [], []
    try:
        for role, serial in [('host', args.host), ('client', args.client)]:
            adb(serial, 'install', '-r', str(args.app_apk))
            adb(serial, 'install', '-r', str(args.test_apk))
            with (args.output / f'{role}-device.txt').open('wb') as log:
                adb(serial, 'shell', 'getprop', stdout=log)
            proc, output = test(serial, 'app.MediaClientUserPathTest#identity', {}, args.output / f'{role}-identity-test.txt')
            processes.append(proc); streams.append(output)
            proc.wait(timeout=45); output.close()
            assert passed(args.output / f'{role}-identity-test.txt'), '真实引擎身份读取失败'
        for role, serial in [('host', args.host), ('client', args.client)]:
            log = (args.output / f'{role}-screenrecord.txt').open('wb')
            record = subprocess.Popen(['adb', '-s', serial, 'shell',
                'screenrecord --time-limit 180 /sdcard/oreach-media-75.mp4 & echo $! > /data/local/tmp/oreach-media-75.pid; wait'],
                stdout=log, stderr=subprocess.STDOUT)
            recordings.append(record); streams.append(log)
        host_identity, client_identity = read(args.host, 'identity.json'), read(args.client, 'identity.json')
        assert host_identity and client_identity, '缺少真实两端身份'
        if args.advertise_ip == '10.0.2.2':
            for serial, port in [(args.host, args.host_port), (args.client, args.client_port)]:
                adb(serial, 'emu', 'redir', 'add', f'udp:{port}:{port}', stdout=subprocess.DEVNULL)
                redirects.append((serial, port))
        old = read(args.host, 'request-ready.json')
        previous = old.get('attempt') if old else None
        params = dict(shared_params, hostHarness=PREFIX + 'app.ProductionHostDeviceHarness', mediaPeerKey=client_identity['public_key'],
                      bindAddress=f'0.0.0.0:{args.host_port}', audio=str(args.audio).lower())
        host, output = test(args.host, 'host.HostSystemTests#' + args.case, params, args.output / 'host-instrumentation.txt')
        processes.append(host); streams.append(output)
        clients = []
        deadline = time.monotonic() + 240
        while host.poll() is None:
            if time.monotonic() >= deadline:
                raise TimeoutError('双设备媒体验收超时')
            request = read(args.host, 'request-ready.json')
            if request and request['attempt'] != previous:
                previous = request['attempt']
                if clients:
                    # 第一连接已经完成；重启只验证新授权/新采集可进入并正常停止。
                    clients[-1][0].wait(timeout=15)
                peer_case = 'app.MediaPeerFaultPathTest#realPeer'
                if not clients and args.case in ('realThirtySecondCaptureAndInputThenRestart', 'realThirtySecondViewOnly'):
                    peer_case = 'app.MediaClientUserPathTest#realClientUserPath'
                path = args.output / f'client-{len(clients)}-instrumentation.txt'
                peer, output = test(args.client, peer_case, dict(shared_params, mediaPeerKey=host_identity['public_key'],
                    mediaTarget=request['device_id'], attempt=previous, audio=str(args.audio).lower(),
                    bindAddress=f'0.0.0.0:{args.client_port}', viewOnly=str(args.view_only).lower(),
                    expectNoMedia=str(args.case in ('deniedConsentNeverBecomesReady', 'cancelPermissionWaitRejectsOldSession')).lower()), path)
                processes.append(peer); streams.append(output); clients.append((peer, path))
            if previous:
                for source, destination, names in [(args.host, args.client, ['fixture.json', 'peer-command.json']),
                                                   (args.client, args.host, ['client-observation.json', 'peer-observation.json'])]:
                    for name in names:
                        document = read(source, name)
                        if document and document.get('attempt') == previous:
                            write(destination, name, document)
            time.sleep(0.2)
        assert passed(args.output / 'host-instrumentation.txt'), 'HostDeviceHarness 失败，保留原始证据'
        for proc, path in clients:
            proc.wait(timeout=20)
            assert passed(path), f'真实客户端用例失败：{path}'
    finally:
        for proc in processes:
            if proc.poll() is None:
                proc.terminate()
        for role, serial in [('host', args.host), ('client', args.client)]:
            subprocess.run(['adb', '-s', serial, 'shell', 'kill -2 $(cat /data/local/tmp/oreach-media-75.pid)'],
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        for record in recordings:
            try:
                record.wait(timeout=10)
            except subprocess.TimeoutExpired:
                record.terminate()
        for output in streams:
            output.close()
        for serial, port in redirects:
            subprocess.run(['adb', '-s', serial, 'emu', 'redir', 'del', f'udp:{port}'],
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        for role, serial in [('host', args.host), ('client', args.client)]:
            subprocess.run(['adb', '-s', serial, 'pull', '/sdcard/oreach-media-75.mp4', str(args.output / f'{role}-screen.mp4')],
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            with (args.output / f'{role}-logcat.txt').open('wb') as log:
                subprocess.run(['adb', '-s', serial, 'logcat', '-d'], stdout=log, stderr=subprocess.STDOUT)
            with (args.output / f'{role}-files.tar').open('wb') as archive:
                subprocess.run(['adb', '-s', serial, 'exec-out', 'run-as', APP, 'tar', '-cf', '-', 'files/media-evidence', 'files/media-fixture'],
                               stdout=archive, stderr=subprocess.DEVNULL)
        (args.output / 'SHA256SUMS').write_text(''.join(
            f'{hashlib.sha256(path.read_bytes()).hexdigest()}  {path.name}\n'
            for path in sorted(args.output.iterdir()) if path.is_file() and path.name != 'SHA256SUMS'))
        # 不以 adb instrument 的零退出码替代 JUnit 结果，不写伪造的 E2E passed 索引。


if __name__ == '__main__':
    main()
