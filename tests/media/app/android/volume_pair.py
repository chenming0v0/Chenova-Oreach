#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""音量双端的启动、当前轮次转移与正常退出；设备操作由既有 cloud_pair 注入。"""
import time
import uuid

from volume_evidence import BINDING_ARGS, CASES, binding, require, validate_header

HOST_TEST = 'app.SessionVolumeUserPathTest#realHostSessionVolume'
CLIENT_TEST = 'app.SessionVolumeUserPathTest#realClientSessionVolume'


def parameters(case, audio, view_only, source, attempt):
    require(CASES[case] == (audio, view_only), 'volume case audio/view-only flags mismatch')
    bound = binding(source)
    return dict({argument: bound[key] for key, argument in BINDING_ARGS.items()}, volumeCase=case, attempt=attempt,
                audio=str(audio).lower(), viewOnly=str(view_only).lower())


def _completed(process, path, passed, role):
    if process.poll() is None:
        return False
    if process.returncode != 0 or not passed(path):
        raise RuntimeError(f'volume {role} instrumentation failed or exited nonzero')
    return True


def run_pair(args, shared, host_identity, client_identity, source, *, launch, read, write, passed, attempts):
    """仅把已经成功退出的真实客户端 release 结果交给 host，异常留外层收集证据。"""
    attempt = str(uuid.uuid4())
    common = dict(shared, **parameters(args.case, args.audio, args.view_only, source, attempt))
    expected_binding = binding(source)
    host = launch(args.host, HOST_TEST, dict(common, mediaPeerKey=client_identity['public_key'],
                  bindAddress=f'0.0.0.0:{args.host_port}'), 'host-system', args.output / 'host-instrumentation.txt')
    client = None
    client_path = args.output / 'client-0-instrumentation.txt'
    ready_sent = release_sent = False
    deadline = time.monotonic() + 300
    while True:
        if time.monotonic() >= deadline:
            raise TimeoutError('volume pair timed out waiting for current-attempt terminal evidence')
        if _completed(host, args.output / 'host-instrumentation.txt', passed, 'host'):
            require(release_sent and len(attempts) == 1, 'volume host exited before client release')
            return
        if client is None:
            request = read(args.host, 'request-ready.json')
            if request and request.get('attempt') == attempt:
                validate_header(request, args.case, attempt, expected_binding, 'running')
                require(request['device_id'] == host_identity['device_id'], 'volume request has wrong host device')
                attempts.append(attempt)
                client = launch(args.client, CLIENT_TEST, dict(common, mediaPeerKey=host_identity['public_key'],
                    mediaTarget=request['device_id'], bindAddress=f'0.0.0.0:{args.client_port}'), 'client-0', client_path)
        if client is not None and not ready_sent:
            ready = read(args.host, 'volume-host-ready.json')
            if ready and ready.get('attempt') == attempt:
                validate_header(ready, args.case, attempt, expected_binding, 'ready')
                write(args.client, 'volume-host-ready.json', ready)
                ready_sent = True
        if client is not None and not release_sent and _completed(client, client_path, passed, 'client'):
            require(ready_sent, 'volume client completed without host ready')
            released = read(args.client, 'volume-client-released.json')
            require(isinstance(released, dict), 'volume client release evidence missing')
            validate_header(released, args.case, attempt, expected_binding, 'passed')
            require(released['release']['authorization_released'] is True and released['release']['closed'] is True,
                    'volume client did not actually release')
            write(args.host, 'volume-client-released.json', released)
            release_sent = True
        time.sleep(0.2)
