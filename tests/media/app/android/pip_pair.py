#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""真实 MainActivity PiP 双端编排；本轮 JUnit 完成后才转交关闭证据。"""
import time
import uuid

from pip_evidence import CASES, BINDING_ARGS, binding, require, validate_header

HOST_TEST = 'app.SystemPipHostTest#realHostForSystemPip'
CLIENT_TEST = 'app.SystemPipUserPathTest#realMainActivityPipRestoreAndDismiss'


def completed(process, path, passed, role):
    if process.poll() is None:
        return False
    require(process.returncode == 0 and passed(path), f'PiP {role} instrumentation failed or exited nonzero')
    return True


def run_pair(args, shared, host_identity, client_identity, source, *, launch, read, write, passed, attempts, network):
    attempt = str(uuid.uuid4())
    expected = binding(source)
    common = dict(shared, **{argument: expected[key] for key, argument in BINDING_ARGS.items()},
                  pipCase=CASES[args.case], attempt=attempt)
    host_path, client_path = args.output / 'host-instrumentation.txt', args.output / 'client-0-instrumentation.txt'
    host = launch(args.host, HOST_TEST, dict(common, mediaPeerKey=client_identity['public_key'],
                  bindAddress=f'0.0.0.0:{args.host_port}'), 'host-system', host_path)
    client = None
    network_ready = ready_sent = release_sent = False
    sent = {}
    deadline = time.monotonic() + 360
    while True:
        if time.monotonic() >= deadline:
            raise TimeoutError('PiP pair timed out before same-attempt JUnit/release evidence')
        if completed(host, host_path, passed, 'host'):
            require(release_sent and len(attempts) == 1, 'PiP host exited before client release')
            return
        if client is None:
            request = read(args.host, 'request-ready.json')
            if request and request.get('attempt') == attempt:
                validate_header(request, args.case, attempt, expected, 'running')
                require(request['device_id'] == host_identity['device_id'], 'PiP request target is not actual host')
                attempts.append(attempt)
                # 正式 MainActivity 使用自身网络选择，不传固定客户端 bind/advertise extras。
                client = launch(args.client, CLIENT_TEST, dict(common, mediaPeerKey=host_identity['public_key'],
                                mediaTarget=request['device_id']), 'client-0', client_path)
        if client is not None:
            if not network_ready:
                probe = read(args.client, 'pip-network-client.json')
                if probe and probe.get('attempt') == attempt:
                    validate_header(probe, args.case, attempt, expected, 'network-ready')
                    network.configure(probe)
                    write(args.client, 'pip-network-ready.json', probe)
                    network_ready = True
            network.tick()
            for serial, destination, names in (
                (args.host, args.client, ('pip-host-ready.json', 'fixture.json', 'formal-probe-response.json')),
                (args.client, args.host, ('formal-probe-request.json',)),
            ):
                for name in names:
                    document = read(serial, name)
                    if not document or document.get('attempt') != attempt:
                        continue
                    if name == 'pip-host-ready.json':
                        validate_header(document, args.case, attempt, expected, 'ready')
                        ready_sent = True
                    key = (serial, name)
                    if sent.get(key) != document:
                        write(destination, name, document)
                        sent[key] = document
            if not release_sent and completed(client, client_path, passed, 'client'):
                require(network_ready and ready_sent, 'PiP client completed before network/host ready')
                released = read(args.client, 'pip-client-released.json')
                require(isinstance(released, dict), 'PiP client release evidence missing')
                validate_header(released, args.case, attempt, expected, 'passed')
                require(all(released['release'][key] is True for key in
                        ('closed', 'surface_removed', 'rust_authorization_revoked', 'old_action_rejected')),
                        'PiP client did not release its actual owner')
                write(args.host, 'pip-client-released.json', released)
                release_sent = True
        time.sleep(0.2)
