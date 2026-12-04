# SPDX-License-Identifier: AGPL-3.0-only
"""真实云端 Windows 同批准双切入口；消费一次编译的桌面包并封存原始 ACK。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import sys
import time
import subprocess
from stream_change_evidence import verify_directory, read_ack_capture

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / 'scripts/media'))
from windows_s1_bundle import (CONTRACT, MAIN, source_contract, verify_runtime, java_command,
                               identity, match_identity, read)
from windows_s1_process import dump, supervise


def cloud_guard():
    if (os.name != 'nt' or os.environ.get('GITHUB_ACTIONS') != 'true' or
            os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted' or
            os.environ.get('RUNNER_OS') != 'Windows' or os.environ.get('RUNNER_ARCH') != 'X64' or
            os.environ.get('GITHUB_REPOSITORY') != 'chenming0v0/Chenova-Oreach' or
            os.environ.get('COMPUTERNAME', '').lower() == 'hei1491'):
        raise RuntimeError('只能在真正 GitHub hosted Windows 执行，禁止本机运行或伪造 runner 环境')


def digest(path):
    with Path(path).open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def prepare_role(args, runtime=None):
    cloud_guard()
    for path in (args.install, args.private_data, args.exchange, args.output, args.producer, args.runtime_bundle):
        if not path.is_absolute():
            raise ValueError('所有输入目录/文件须为绝对路径')
    if not args.exchange.is_dir():
        raise ValueError('需要本次独占交换目录')
    actual = source_contract(args.runtime_sha)
    runtime = runtime or verify_runtime(args.runtime_bundle)
    for key in ('contract_sha', 'runtime_sha', 'ornova_profile_sha', 'source_sha'):
        if runtime[key] != actual[key]:
            raise ValueError('运行包与真实 checkout 合同不同：' + key)
    if args.ornova_profile_sha != actual['ornova_profile_sha']:
        raise ValueError('Ornova profile 参数不同于真实 pin')
    if args.install.resolve() != (args.runtime_bundle / 'install').resolve():
        raise ValueError('install 不属于已核验的完整运行包')
    producer = read(args.producer)
    match_identity(producer, identity(args.producer_run, args.producer_attempt))
    if producer != runtime['producer'] or digest(args.producer) != runtime['producer_sha256']:
        raise ValueError('同候选 producer 与桌面运行包不一致')
    args.output.mkdir(parents=True, exist_ok=False)
    args.private_data.mkdir(parents=True, exist_ok=False)
    env = os.environ.copy()
    # 父进程已有采集环境不得泄漏给 host 或复用到另一个 Auth。
    for key in tuple(env):
        if key.startswith('OREACH_STREAM_ACK_'):
            env.pop(key)
    env.update(OREACH_STREAM_ROLE=args.role, OREACH_STREAM_EXCHANGE=str(args.exchange),
               OREACH_STREAM_OUTPUT=str(args.output), OREACH_MEDIA_INSTALL_ROOT=str(args.install),
               OREACH_MEDIA_PRIVATE_DATA=str(args.private_data), OREACH_MEDIA_ADVERTISE_IP=args.advertise_ip or '',
               SDL_AUDIODRIVER='wasapi', PATH=str(args.install / 'resources/native') + os.pathsep + env['PATH'])
    if args.os_evidence:
        env['OREACH_STREAM_OS_EVIDENCE'] = str(args.os_evidence)
    if args.capture_result_ack and args.role == 'client':
        ack_directory = args.output / 'ack'
        ack_directory.mkdir()
        env.update(OREACH_STREAM_ACK_DIR=str(ack_directory), OREACH_STREAM_ACK_SOURCE_SHA=actual['source_sha'],
                   OREACH_STREAM_ACK_RUN_ID=os.environ['GITHUB_RUN_ID'], OREACH_STREAM_ACK_RUN_ATTEMPT=os.environ['GITHUB_RUN_ATTEMPT'])
    files = [args.install / 'resources/native' / name for name in
             ('oreach_engine.dll', 'oreach_media_client.dll', 'oreach_windows_media.dll', 'oreach_tsnet.dll')]
    files.append(args.install / 'resources/media/sunshine/sunshine.exe')
    report = dict(status='failed', role=args.role, **actual, producer_sha256=digest(args.producer),
                  producer=producer, skips=0, runtime_manifest_sha256=digest(args.runtime_bundle / 'runtime.json'),
                  binaries={str(p.relative_to(args.install)): digest(p) for p in files})
    dump(args.output / 'runner.json', report)
    return report, dict(command=java_command(args.runtime_bundle, args.output), cwd=ROOT, env=env,
                        log=args.output / 'engine-cloud.log')


def finish_role(args, report, process):
    """失败也登记所有原始文件及 ACK 关闭状态；完整封存不等于该端通过。"""
    report.update(exit_code=process.get('exit_code'), pid=process.get('pid'))
    errors = []
    role = {}
    try:
        role = read(args.output / f'{args.role}-result.json')
        if (role.get('source_sha') != report['source_sha'] or role.get('closed') is not True or
                role.get('surface_released') is not True or role.get('error') is not None or
                role.get('cleanup_errors') != [] or role.get('pid') != report['pid']):
            raise ValueError('缺少同候选完整 Stop/Surface/Engine 关闭结果')
    except Exception as error:
        errors.append(str(error))
    if args.capture_result_ack and args.role == 'client':
        captures = list((args.output / 'ack').glob('*.jsonl'))
        report['ack_files'] = [p.relative_to(args.output).as_posix() for p in captures]
        try:
            if len(captures) != 1:
                raise ValueError('客户端必须有且仅有一个 Auth 的原始 ACK 文件')
            path = captures[0]
            report['ack_log'] = path.relative_to(args.output).as_posix()
            deadline = time.monotonic() + 5
            while not path.with_suffix('.closed.json').is_file() and time.monotonic() < deadline:
                time.sleep(.05)
            acks = read_ack_capture(path, report['source_sha'], report['run_id'], report['run_attempt'])
            if any(a['session_id'] != role.get('session_id') for a in acks):
                raise ValueError('ACK 与本次会话不一致')
            report['ack_capture'] = 'complete'
        except Exception as error:
            report['ack_capture'] = 'failed'
            errors.append(str(error))
    if report['exit_code'] != 0:
        errors.append('真实 JVM 未正常退出')
    report['errors'] = errors
    report['status'] = 'failed' if errors else 'role_completed_awaiting_pair_verification'
    report['artifacts'] = {p.relative_to(args.output).as_posix(): digest(p)
                           for p in args.output.rglob('*') if p.is_file() and p.name != 'runner.json'}
    dump(args.output / 'runner.json', report)
    return report


def run(args):
    report, spec = prepare_role(args)
    processes = supervise({args.role: spec}, args.exchange, args.output, timeout=420)
    finish_role(args, report, processes['processes'].get(args.role, {}))
    if processes['status'] != 'processes_completed' or report['status'] == 'failed':
        raise RuntimeError('真实媒体/回收/ACK 失败，检查 runner.json 和原始日志')


def main():
    p = argparse.ArgumentParser(description=__doc__)
    sub = p.add_subparsers(dest='action', required=True)
    r = sub.add_parser('run')
    r.add_argument('--role', required=True, choices=('host', 'client'))
    for name in ('install', 'private-data', 'exchange', 'output', 'producer', 'runtime-bundle'):
        r.add_argument('--' + name, type=Path, required=True)
    for name in ('runtime-sha', 'ornova-profile-sha', 'producer-run', 'producer-attempt'):
        r.add_argument('--' + name, required=True)
    r.add_argument('--advertise-ip')
    r.add_argument('--os-evidence', type=Path)
    r.add_argument('--capture-result-ack', action='store_true')
    v = sub.add_parser('verify')
    for name in ('client', 'host', 'ack-log', 'output'):
        v.add_argument('--' + name, type=Path, required=True)
    v.add_argument('--source-sha', required=True)
    args = p.parse_args()
    if args.action == 'run':
        if args.role == 'host' and not args.advertise_ip:
            p.error('host 需要真实对端可达的 --advertise-ip')
        if args.role == 'client' and not args.os_evidence:
            p.error('client 需要真实 host OS 窗口的 --os-evidence')
        run(args)
    else:
        result = dict(status='failed', source_sha=args.source_sha)
        try:
            result = verify_directory(args.client, args.host, args.ack_log, args.source_sha)
        except Exception as error:
            result['error'] = str(error)
            raise
        finally:
            dump(args.output, result)
        print(json.dumps(result))


if __name__ == '__main__':
    main()
