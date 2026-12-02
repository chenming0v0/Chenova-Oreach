# SPDX-License-Identifier: AGPL-3.0-only
"""GitHub-hosted Windows 同机双 JVM/Engine S1；真实 QUIC loopback，不表示跨机器/NAT。"""
import argparse
import os
from pathlib import Path
import subprocess
import sys
from types import SimpleNamespace

import run_stream_change as role_runner
from run_stream_change import cloud_guard, digest, read, ROOT
from windows_s1_bundle import identity, match_identity, source_contract, verify_runtime
from windows_s1_process import dump, supervise, ProcessTree
from hosted_pair_evidence import verify_hosted_pair


def preparation(path):
    expected = {key: identity()[key] for key in ('source_sha', 'run_id', 'run_attempt')}
    prepared = read(path / 'preparation.json')
    match_identity(prepared, expected)
    if prepared.get('status') != 'passed':
        raise ValueError('真实交互桌面/声音准备未通过')
    manifest = read(path / 'preparation-manifest.json')
    match_identity(manifest, expected)
    for item in manifest['files']:
        actual = (path / item['path']).resolve()
        if not actual.is_relative_to(path.resolve()) or digest(actual) != item['sha256'] or actual.stat().st_size != item['size']:
            raise ValueError('交互准备原始证据摘要不符')
    audio = read(path / 'audio/render-endpoints.json')
    if (audio['identity']['git_sha'] != expected['source_sha'] or str(audio['identity']['run_id']) != expected['run_id']):
        raise ValueError('声音端点不属于本次云端运行')
    default = [v for v in audio['endpoints'] if v.get('IsDefault') is True and v.get('Role') == 'Multimedia']
    if len(default) != 1 or not all(v in default[0]['FriendlyName'] for v in ('CABLE Input', 'VB-Audio')):
        raise ValueError('缺少已验签准备的真实默认 Render endpoint')
    from hosted_desktop.desktop import desktop_snapshot
    desktop = desktop_snapshot()
    if not desktop['user_interactive'] or desktop['session_id'] == 0:
        raise ValueError('真实桌面不是交互会话')
    return dict(preparation_sha256=digest(path / 'preparation-manifest.json'), desktop=desktop, audio_endpoint=default[0])


def run(args):
    cloud_guard()
    args.output.mkdir(parents=True, exist_ok=False)
    report = dict(status='failed', topology='github-hosted-windows-same-machine-two-jvms-quic-loopback',
                  coverage='manual-authorization-shared-controller-production-surface-mapper-queue', **identity())
    roles, specs, processes = {}, {}, {}
    os_window = None
    window_tree = None
    window_log = None
    tone_started = False
    try:
        if (args.private == args.output or args.private.is_relative_to(args.output) or args.output.is_relative_to(args.private)):
            raise ValueError('私有身份/交换目录必须与公开证据分离')
        args.private.mkdir(parents=True, exist_ok=False)
        exchange = args.private / 'exchange'; exchange.mkdir()
        from windows_s1_topology import inspect_topology, require_topology
        report['topology_preflight'] = inspect_topology()
        require_topology()
        runtime = verify_runtime(args.bundle)
        contract = source_contract(runtime['runtime_sha'])
        for key in contract:
            if runtime.get(key) != contract[key]:
                raise ValueError('运行包与当前 source/run/attempt/合同不一致：' + key)
        report['runtime_manifest_sha256'] = digest(args.bundle / 'runtime.json')
        report['preparation'] = preparation(args.preparation)
        if args.os_window != (args.bundle / 'tools/oreach-host-os-window.exe').resolve():
            raise ValueError('OS 窗口必须来自同一次封存的完整运行包')
        report['os_window_sha256'] = digest(args.os_window)
        report['os_window_source_sha256'] = digest(ROOT / 'tests/media/windows-host/os_window.cpp')
        from cloud_tools import prepare
        prepare(args.output / 'tooling')
        from cloud_audio import tone
        import winsound
        report['tone_frequency_hz'] = tone(args.output / 'source-tone.wav')
        winsound.PlaySound(str(args.output / 'source-tone.wav'), winsound.SND_FILENAME | winsound.SND_ASYNC | winsound.SND_LOOP)
        tone_started = True
        os_evidence = exchange / 'os-window.json'
        window_tree = ProcessTree()
        window_log = (args.output / 'os-window.log').open('w', encoding='utf-8')
        os_window = subprocess.Popen([str(args.os_window), str(os_evidence)], stdout=window_log, stderr=subprocess.STDOUT)
        window_tree.remember(os_window)
        report['os_window_pid'] = os_window.pid
        for role in ('host', 'client'):
            options = SimpleNamespace(role=role, install=args.bundle / 'install', runtime_bundle=args.bundle,
                producer=args.bundle / 'producer.json', private_data=args.private / role, exchange=exchange,
                output=args.output / role, runtime_sha=runtime['runtime_sha'], ornova_profile_sha=runtime['ornova_profile_sha'],
                producer_run=runtime['producer']['run_id'], producer_attempt=runtime['producer']['run_attempt'],
                advertise_ip='127.0.0.1' if role == 'host' else None, capture_result_ack=role == 'client', os_evidence=os_evidence)
            record, spec = role_runner.prepare_role(options, runtime)
            roles[role] = (options, record); specs[role] = spec
        processes = supervise(specs, exchange, args.output, timeout=args.timeout, auxiliary=os_window)
        report['processes'] = processes
        # 先封存两端，任一失败都不得跳过另一端的日志与 ACK 关闭检查。
        for role, (options, record) in roles.items():
            role_runner.finish_role(options, record, processes['processes'].get(role, {}))
        report['identities'] = {role: digest(exchange / f'{role}.identity') for role in roles}
        dump(args.output / 'pair.json', report)
        result = verify_hosted_pair(args.output, report['source_sha'], require_passed=False)
        report.update(status='passed', validation=result)
    except BaseException as error:
        report['error'] = repr(error)
    finally:
        for role, (options, record) in roles.items():
            if record.get('exit_code') is None:
                try:
                    role_runner.finish_role(options, record, processes.get('processes', {}).get(role, {}))
                except Exception as error:
                    report.setdefault('collection_errors', []).append(role + ': ' + repr(error))
        cleanup_errors = []
        if tone_started:
            try:
                import winsound
                winsound.PlaySound(None, 0)
            except Exception as error:
                cleanup_errors.append(repr(error))
        if os_window is not None:
            try:
                if window_tree is not None:
                    window_tree.remember(os_window)
                    window_tree.close()
                os_window.wait(timeout=10)
            except Exception as error:
                cleanup_errors.append(repr(error))
        if window_log is not None:
            window_log.close()
        report['auxiliary_cleanup'] = 'passed' if not cleanup_errors else 'failed'
        report['cleanup_errors'] = cleanup_errors
        if cleanup_errors or report.get('collection_errors'):
            report['status'] = 'failed'
        report['artifacts'] = {p.relative_to(args.output).as_posix(): digest(p)
                               for p in args.output.rglob('*') if p.is_file() and p.name not in ('pair.json', 'SHA256SUMS')}
        dump(args.output / 'pair.json', report)
        from provenance import checksum_directory
        checksum_directory(args.output)
    if report['status'] != 'passed':
        raise RuntimeError('云端同机双进程 S1 失败；双端原始日志与关闭封存见 pair.json')
    verify_hosted_pair(args.output, report['source_sha'])
    return report


def main():
    p = argparse.ArgumentParser(description=__doc__)
    sub = p.add_subparsers(dest='action', required=True)
    r = sub.add_parser('run')
    for name in ('bundle', 'preparation', 'os-window', 'private', 'output'):
        r.add_argument('--' + name, type=Path, required=True)
    r.add_argument('--timeout', type=int, default=420)
    v = sub.add_parser('verify')
    v.add_argument('--output', type=Path, required=True)
    v.add_argument('--source-sha', required=True)
    args = p.parse_args()
    if args.action == 'run':
        if args.timeout < 120 or args.timeout > 900:
            p.error('双端期限必须在 120–900 秒内')
        for name in ('bundle', 'preparation', 'os_window', 'private', 'output'):
            setattr(args, name, getattr(args, name).resolve())
        run(args)
    else:
        print(verify_hosted_pair(args.output.resolve(), args.source_sha))


if __name__ == '__main__':
    main()
