# SPDX-License-Identifier: AGPL-3.0-only
"""真正云端独立workspace入口；本机只允许AST解析此文件，不执行。"""
from __future__ import annotations
import argparse
import os
from pathlib import Path
import platform
import secrets
import shutil
import signal
import subprocess
import sys
import time

import stream_cloud_evidence as proof


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument('--source', type=Path, required=True)
    parser.add_argument('--work', type=Path, required=True)
    parser.add_argument('--route', choices=['quic', 'tailnet'], required=True)
    parser.add_argument('--oreach-sha', required=True)
    args = parser.parse_args()
    if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted':
        raise SystemExit('只允许真正GitHub托管runner')
    if platform.system() != 'Linux':
        raise SystemExit('此门禁要求GitHub hosted Ubuntu')
    source, work = args.source.resolve(), args.work.resolve()
    if work.is_relative_to(source) or work.exists():
        raise SystemExit('--work必须是检出目录之外的全新临时目录')
    work.mkdir(parents=True)
    evidence = work / 'evidence'
    evidence.mkdir()
    env = os.environ.copy()
    env.update(OREACH_MEDIA_CLOUD_ACK='hosted-runner', CI='true', CARGO_TARGET_DIR=str(work / 'target'),
               GOTOOLCHAIN='local', GOFLAGS='-mod=readonly -tags=ts_omit_logtail', CGO_ENABLED='1',
               CARGO_TERM_COLOR='never', RUST_BACKTRACE='1')
    results = {'run_id': env.get('GITHUB_RUN_ID'), 'attempt': env.get('GITHUB_RUN_ATTEMPT'),
               'event_sha': env.get('GITHUB_SHA'), 'route': args.route, 'checks': [],
               'media_presented': False, 'input_feedback_verified': False,
               'tailnet_fin_gate': 'pending' if args.route == 'tailnet' else 'not_selected', 'status': 'running'}
    root, native = work / 'workspace', work / 'tsnet'
    cargo = ['cargo', '+' + proof.RUST]
    control_process = control_log = None

    def execute(label: str, command: list[str], cwd: Path = root, timeout: int = 1200) -> None:
        check = {'name': label, 'command': command, 'exit_code': None}
        results['checks'].append(check)
        with (evidence / (label + '.log')).open('w', encoding='utf-8') as log:
            process = subprocess.Popen(command, cwd=cwd, env=env, stdout=log,
                                       stderr=subprocess.STDOUT, start_new_session=True)
            try:
                check['exit_code'] = process.wait(timeout=timeout)
            except subprocess.TimeoutExpired:
                os.killpg(process.pid, signal.SIGKILL)
                process.wait()
                check['timeout'] = True
                raise
        if check['exit_code']:
            raise RuntimeError(f'{label}失败，见{label}.log')

    try:
        revisions = proof.sources(source, args.oreach_sha, evidence)
        tool_info = {
            'rustc': proof.output(['rustc', '+' + proof.RUST, '--version', '--verbose'], work),
            'cargo': proof.output(cargo + ['--version'], work),
            'go': proof.output(['go', 'version'], work), 'python': platform.python_version(),
            'cc': proof.output([env.get('CC', 'gcc-13'), '--version'], work),
            'cc_version': proof.output([env.get('CC', 'gcc-13'), '-dumpfullversion'], work),
        }
        proof.dump(evidence / 'BUILD-INFO.json', {'sources': revisions, 'tools': tool_info,
            'runner_os': env.get('RUNNER_OS'), 'runner_environment': env.get('RUNNER_ENVIRONMENT'),
            'image_os': env.get('ImageOS'), 'image_version': env.get('ImageVersion'),
            'run_id': env.get('GITHUB_RUN_ID'), 'run_attempt': env.get('GITHUB_RUN_ATTEMPT'),
            'route': args.route, 'tailscale': 'v1.105.0-pre.0.20261118173401-6a92f86aceb2', 'os_release': Path('/etc/os-release').read_text()})
        if (tool_info['python'] != proof.PYTHON or f'go{proof.GO} ' not in tool_info['go']
                or not tool_info['rustc'].startswith(f'rustc {proof.RUST} ')
                or tool_info['cc_version'] != '13.3.0'):
            raise RuntimeError('实际工具版本不符合固定版本')
        oreach = source / 'Chenova-Oreach'
        shutil.copy2(oreach / '.github/workflows/media-transport-control.yml', evidence / 'media-transport-control.yml')
        excluded = shutil.ignore_patterns('.git', 'target', '__pycache__', '*.pyc')
        root.mkdir()
        for relative in ['engine/media-transport', 'engine/media-api', 'engine/tunnel', 'tests/media/transport']:
            shutil.copytree(oreach / relative, root / relative, ignore=excluded)
        shutil.copytree(source / 'Chenova-Ornova/impl', root / 'ornova', ignore=excluded)
        shutil.copytree(oreach / 'engine/native/tsnet', native, ignore=excluded)
        shutil.copytree(oreach / 'tests/media/transport/cloudcontrol', native / 'cloudcontrol')
        (root / 'Cargo.toml').write_text('''# SPDX-License-Identifier: AGPL-3.0-only
[workspace]
members = ["engine/media-transport", "engine/media-api", "engine/tunnel", "tests/media/transport", "ornova"]
resolver = "2"
[workspace.package]
version = "0.2.0-control2.1"
edition = "2021"
rust-version = "1.100.1"
license = "AGPL-3.0-only"
repository = "https://github.com/chenming0v0/Chenova-Oreach"
[workspace.dependencies]
ornova = { path = "ornova" }
''', encoding='utf-8')
        if args.route == 'quic':
            execute('production-sources', [sys.executable, '-B',
                str(oreach / 'tests/media/protocol/mtu/sources_cloud.py'),
                '--work', str(work / 'production-sources'),
                '--output', str(evidence / 'production-sources.json'),
                '--source-sha', args.oreach_sha], cwd=oreach)
        seed = oreach / 'tests/media/transport/Cargo.lock'
        approved = oreach / 'engine/Cargo.lock'
        shutil.copy2(seed, root / 'Cargo.lock')
        shutil.copy2(seed, evidence / 'Cargo.seed.lock')
        shutil.copy2(approved, evidence / 'Cargo.approved.lock')
        for name in ['go.mod', 'go.sum']:
            shutil.copy2(native / name, evidence / name)
        proof.archive(root, native, evidence)
        # 独立workspace只允许基线锁或主引擎锁已固定的registry依赖。
        execute('resolve', cargo + ['metadata', '--format-version=1'])
        proof.check_lock(seed, root / 'Cargo.lock', approved)
        shutil.copy2(root / 'Cargo.lock', evidence / 'Cargo.lock')
        execute('compile', cargo + ['test', '--locked', '-p', 'oreach-media-transport',
                                    '-p', 'media-route-cloud-tests', '--no-run'])
        execute('unit', cargo + ['test', '--locked', '-p', 'oreach-media-transport', '--lib',
                                 '--', '--test-threads=1'])
        results['unit'] = proof.test_summary(evidence / 'unit.log', proof.STREAM_TESTS['unit'])
        execute('stream-budget', cargo + ['test', '--locked', '-p', 'media-route-cloud-tests',
            '--test', 'stream_epoch', 'fixed_packet_', '--', '--test-threads=1'])
        results['stream_budget'] = proof.test_summary(
            evidence / 'stream-budget.log', proof.STREAM_TESTS['budget'], filtered=12)
        if args.route == 'quic':
            execute('quic', cargo + ['test', '--locked', '-p', 'media-route-cloud-tests', '--test',
                                     'quic_routes', '--', '--include-ignored', '--show-output', '--test-threads=1'])
            required = {'six_channels_fin_boundaries_mtu_and_port_ownership',
                        'conflict_rolls_back_whole_group_and_lease_revocation_releases_ports',
                        'oversize_is_terminal_and_records_actual_length',
                        'route_ids_source_mappings_and_old_generation_are_isolated',
                        'cancellation_breaks_tcp_backpressure_and_does_not_close_media_session',
                        'authenticated_sessions_reusing_wire_number_remain_isolated',
                        'shutdown_is_final_and_rejects_later_open',
                        'quic_faults::asymmetric_receive_keeps_half_closed_tcp_and_routes_alive',
                        'quic_faults::server_fin_preserves_client_upload_on_all_tcp_channels',
                        'mtu::production_packet_budget_keeps_real_error_boundary',
                        'mtu::production_1400_packets_cross_all_proxy_channels',
                        'mtu::pmtu_wait_is_revocable_and_does_not_take_readers',
                        'mtu::pmtu_unavailable_returns_bounded_error_with_actual_limit'}
            results['quic'] = proof.test_summary(evidence / 'quic.log', required)
            execute('stream-quic', cargo + ['test', '--locked', '-p', 'media-route-cloud-tests',
                '--test', 'stream_epoch', 'quic_', '--', '--include-ignored', '--show-output', '--test-threads=1'])
            results['stream_quic'] = proof.test_summary(
                evidence / 'stream-quic.log', proof.STREAM_TESTS['quic'], filtered=6)
            execute('pmtu', cargo + ['test', '--locked', '-p', 'ornova', '--test', 'media_mtu',
                                    '--', '--show-output', '--test-threads=1'])
            results['pmtu'] = proof.test_summary(evidence / 'pmtu.log', {
                'default_1500_ipv4_and_ipv6_carry_full_upstream_packets',
                'lowered_paths_keep_exact_packets_and_reject_1400_plus_envelope',
                'asymmetric_path_does_not_cap_receive_by_reverse_send_mtu',
                'live_path_shrink_returns_real_smaller_limit'})
        else:
            execute('go-download', ['go', 'mod', 'download', 'tailscale.com'], native)
            execute('go-bridge', [sys.executable, str(native / 'ci/go.py'), 'test', '-race', '-count=1', '-timeout=10m', '-v', './internal/bridge'], native)
            library = work / 'liboreach_tsnet.so'
            execute('tsnet-build', [sys.executable, str(native / 'ci/go.py'), 'build', '-trimpath', '-buildvcs=false', '-buildmode=c-shared',
                                     '-o', str(library), '.'], native)
            shutil.copy2(library, evidence / library.name)
            shutil.copy2(library.with_suffix('.h'), evidence / 'generated-abi.h')
            shutil.copy2(native / 'include/oreach_tsnet.h', evidence / 'oreach_tsnet.h')
            results['tsnet_library_bytes'] = proof.file_size(library)
            env['OREACH_TSNET_TEST_LIBRARY'] = str(library)
            execute('abi', [sys.executable, '-B', str(native / 'ci/smoke_abi.py'), str(library)], native)
            env['OREACH_TSNET_TEST_AUTH_KEY'] = 'route63-' + secrets.token_hex(32)
            ready, stop = work / 'control-ready.json', work / 'control-stop'
            env['OREACH_TSNET_CONTROL_READY'], env['OREACH_TSNET_CONTROL_STOP'] = str(ready), str(stop)
            control_log = (evidence / 'testcontrol.log').open('w', encoding='utf-8')
            control_process = subprocess.Popen([sys.executable, str(native / 'ci/go.py'), 'test', '-v', './cloudcontrol', '-run',
                '^TestMediaRouteControl$', '-count=1', '-timeout=20m'], cwd=native, env=env,
                stdout=control_log, stderr=subprocess.STDOUT, start_new_session=True)
            deadline = time.monotonic() + 600
            while not ready.exists():
                if control_process.poll() is not None or time.monotonic() > deadline:
                    raise RuntimeError('真实testcontrol启动失败，见testcontrol.log')
                time.sleep(0.1)
            import json
            env['OREACH_TSNET_TEST_CONTROL'] = json.loads(ready.read_text())['url']
            execute('tailnet', cargo + ['test', '--locked', '-p', 'media-route-cloud-tests', '--test',
                                       'tailnet_routes', '--', '--include-ignored', '--test-threads=1'])
            required = {'tailnet_fin_contract_gate', 'tailnet_six_channels_native_sockets_and_cancel',
                'tailnet_socket::tailnet_socket_fin_idempotence_cancel_udp_and_bind',
                'tailnet_socket::tailnet_conflict_rolls_back_and_revocation_releases_ports',
                'tailnet_limits::tailnet_mtu_and_operation_cancel_release_six_ports'}
            results['tailnet'] = proof.test_summary(evidence / 'tailnet.log', required)
            # 新目标仍在同一真实 testcontrol 和动态库环境内；各测试自行创建并登录双 Node。
            execute('stream-tailnet', cargo + ['test', '--locked', '-p', 'media-route-cloud-tests',
                '--test', 'stream_epoch', 'stream_epoch_tailnet::', '--',
                '--include-ignored', '--show-output', '--test-threads=1'])
            results['stream_tailnet'] = proof.test_summary(
                evidence / 'stream-tailnet.log', proof.STREAM_TESTS['tailnet'], filtered=12)
            results['tailnet_fin_gate'] = 'passed'
            if control_process:
                (work / 'control-stop').touch()
                results['testcontrol_exit_code'] = control_process.wait(timeout=30)
                control_process = None
                control_log.close()
                control_log = None
                if results['testcontrol_exit_code'] != 0:
                    raise RuntimeError('传输testcontrol退出失败')
            consent_work = work / 'tailnet-media-consent'
            consent_evidence = evidence / 'tailnet-media-consent'
            try:
                execute('tailnet-media-consent', [sys.executable, '-B',
                    str(oreach / 'tests/media/transport/tailnet_media_cloud.py'),
                    '--oreach', str(oreach), '--work', str(consent_work),
                    '--oreach-sha', args.oreach_sha], cwd=oreach, timeout=2400)
            finally:
                if (consent_work / 'evidence').is_dir():
                    shutil.copytree(consent_work / 'evidence', consent_evidence)
        results['status'] = 'selected_transport_tests_passed'
    except Exception as exc:
        results.update(status='failed', error=str(exc))
        raise
    finally:
        if control_process:
            (work / 'control-stop').touch()
            try:
                code = control_process.wait(timeout=30)
                results['testcontrol_exit_code'] = code
                if code:
                    results['status'] = 'failed'
            except subprocess.TimeoutExpired:
                os.killpg(control_process.pid, signal.SIGKILL)
                control_process.wait()
                results.update(status='failed', testcontrol_exit_code='timeout')
        if control_log:
            control_log.close()
        if native.exists():
            for name in ['go.mod', 'go.sum']:
                if (native / name).exists() and (evidence / name).exists() and proof.file_size(native / name) != proof.file_size(evidence / name):
                    results.update(status='failed', error=f'{name}被构建意外改写')
        proof.dump(evidence / 'results.json', results)
        proof.checksums(evidence)
    if results['status'] == 'failed':
        raise SystemExit(1)
    print(evidence)


if __name__ == '__main__':
    main()
