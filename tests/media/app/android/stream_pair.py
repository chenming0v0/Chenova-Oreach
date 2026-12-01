# SPDX-License-Identifier: AGPL-3.0-only
"""复用正式Phone网络入口；先8000，完整停止后重新批准14000。"""
import time
from stream_evidence import FORMAL_CASE, STOP_CASE, HOST_TESTS, CLIENT_TESTS, check_test, require
from volume_evidence import BINDING_ARGS, binding


def run_pair(args, shared, host_identity, client_identity, source, *, launch, read, write, attempts):
    expected = binding(source)
    common = dict(shared, **{argument: expected[key] for key, argument in BINDING_ARGS.items()},
                  streamCase=args.case, streamFps='30', audio=str(args.audio).lower(),
                  revokeStage='input_paused', expectNoMedia=str(args.case == STOP_CASE).lower())
    old = read(args.host, 'request-ready.json')
    previous = old.get('attempt') if old else None
    host_path = args.output / 'host-instrumentation.txt'
    host = launch(args.host, HOST_TESTS[args.case], dict(common, mediaPeerKey=client_identity['public_key'],
        bindAddress=f'0.0.0.0:{args.host_port}'), 'host-system', host_path)
    clients = []
    deadline = time.monotonic() + (480 if args.case == FORMAL_CASE else 240)
    budgets = (8000, 14000) if args.case == FORMAL_CASE else (14000,)
    while host.poll() is None:
        if time.monotonic() >= deadline:
            raise TimeoutError('真实配置双端路径未在限时内完成')
        request = read(args.host, 'request-ready.json')
        if request and request.get('attempt') != previous:
            if clients:
                process, path = clients[-1]
                process.wait(timeout=30)
                check_test(path, CLIENT_TESTS[args.case], process.returncode)
            require(len(clients) < len(budgets), 'unexpected extra configuration approval')
            require(request['binding'] == expected and request['case'] == args.case and
                    request['device_id'] == host_identity['device_id'] and request['stream_bitrate_kbps'] == budgets[len(clients)],
                    'configuration request is not bound to this run/round')
            previous = request['attempt']
            attempts.append(previous)
            path = args.output / f'client-{len(clients)}-instrumentation.txt'
            client = launch(args.client, CLIENT_TESTS[args.case], dict(common, mediaPeerKey=host_identity['public_key'],
                mediaTarget=request['device_id'], attempt=previous, streamBitrateKbps=str(budgets[len(clients)]),
                bindAddress=f'0.0.0.0:{args.client_port}'), f'client-{len(clients)}', path)
            clients.append((client, path))
        if previous in attempts:
            for source_serial, destination, names in (
                (args.host, args.client, ('fixture.json', 'peer-command.json', 'formal-probe-response.json')),
                (args.client, args.host, ('client-observation.json', 'peer-observation.json', 'formal-probe-request.json')),
            ):
                for name in names:
                    document = read(source_serial, name)
                    if document and document.get('attempt') == previous:
                        write(destination, name, document)
        time.sleep(0.2)
    check_test(host_path, HOST_TESTS[args.case], host.returncode)
    require(len(clients) == len(budgets), 'missing configuration client approval')
    for process, path in clients:
        process.wait(timeout=30)
        check_test(path, CLIENT_TESTS[args.case], process.returncode)
