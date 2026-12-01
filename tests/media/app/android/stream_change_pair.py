# SPDX-License-Identifier: AGPL-3.0-only
"""同批准S1双端入口；由父cloud_pair提供安装、身份、设备与finally归档。"""
import os
import time
from stream_change_evidence import HOST_TESTS, CLIENT_TESTS, POSITIVE, PROJECTION_STOP, PHASE_STOP
from stream_evidence import check_test, require
from volume_evidence import binding, BINDING_ARGS


STOP_PHASES = ('validating', 'preparing', 'peer_prepared', 'draining', 'committing', 'starting', 'awaiting_receipts', 'finalizing')
REVOKE_STAGES = ('input_paused', 'detached', 'before_codec', 'codec_started', 'before_attach', 'attached')
STREAM_FPS = (30, 60, 90, 120, 144)


def validate_options(args):
    require(args.case in HOST_TESTS and not args.view_only, 'S1场景必须使用真实输入')
    require(args.stream_fps in STREAM_FPS and args.stop_phase in STOP_PHASES and args.revoke_stage in REVOKE_STAGES,
            'S1阶段或帧率参数无效')
    require(args.case == POSITIVE or not args.audio, 'S1停止场景必须使用muted')
    require(args.case != POSITIVE or args.stream_fps == 30, 'S1双切正例固定30FPS')
    require(args.case != PROJECTION_STOP or args.revoke_stage == 'input_paused' or args.stream_fps != 30,
            'detach/codec/attach阶段必须请求设备真实支持的不同模式')


def require_hosted():
    if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted':
        raise RuntimeError('S1媒体只能在真正GitHub hosted云端执行')


def run_pair(args, shared, host_identity, client_identity, source, *, launch, read, write, attempts):
    require_hosted()
    validate_options(args)
    return drive_pair(args, shared, host_identity, client_identity, source,
        launch=launch, read=read, write=write, attempts=attempts)


def drive_pair(args, shared, host_identity, client_identity, source, *, launch, read, write, attempts):
    """仅调度注入的IO；生产入口先核hosted，文件回归使用独立mock IO。"""
    expected = binding(source)
    common = dict(shared, **{argument: expected[key] for key, argument in BINDING_ARGS.items()},
                  streamCase=args.case, audio=str(args.audio).lower(),
                  revokeStage=getattr(args, 'revoke_stage', 'input_paused'),
                  streamFps=str(getattr(args, 'stream_fps', 30)),
                  stopPhase=getattr(args, 'stop_phase', 'awaiting_receipts'))
    old = read(args.host, 'request-ready.json')
    previous = old.get('attempt') if old else None
    host_path = args.output / 'host-instrumentation.txt'
    host = launch(args.host, HOST_TESTS[args.case], dict(common, mediaPeerKey=client_identity['public_key'],
        bindAddress=f'0.0.0.0:{args.host_port}'), 'host-system', host_path)
    client = None
    path = args.output / 'client-0-instrumentation.txt'
    deadline = time.monotonic() + 300
    while host.poll() is None:
        if time.monotonic() > deadline:
            raise TimeoutError('同批准S1双端测试超时')
        request = read(args.host, 'request-ready.json')
        if request and request.get('attempt') != previous:
            require(client is None, 'S1 unexpectedly created another approval')
            require(request['binding'] == expected and request['case'] == args.case and
                    request['stream_bitrate_kbps'] == 8000 and request['device_id'] == host_identity['device_id'],
                    'S1 request source/identity/default mismatch')
            previous = request['attempt']; attempts.append(previous)
            client = launch(args.client, CLIENT_TESTS[args.case], dict(common,
                mediaPeerKey=host_identity['public_key'], mediaTarget=host_identity['device_id'], attempt=previous,
                bindAddress=f'0.0.0.0:{args.client_port}'), 'client-0', path)
        if previous in attempts:
            for source_serial, destination, names in (
                (args.host, args.client, ('fixture.json', 'stream-change-host.json')),
                (args.client, args.host, ('client-observation.json', 'stream-change-client.json', 'stream-change-stop.json')),
            ):
                for name in names:
                    document = read(source_serial, name)
                    if document and document.get('attempt') == previous:
                        write(destination, name, document)
        time.sleep(0.1)
    check_test(host_path, HOST_TESTS[args.case], host.returncode)
    require(client is not None and len(attempts) == 1, 'S1 requires exactly one approval/client')
    client.wait(timeout=30)
    check_test(path, CLIENT_TESTS[args.case], client.returncode)
