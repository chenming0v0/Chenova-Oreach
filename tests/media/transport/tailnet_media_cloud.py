# SPDX-License-Identifier: AGPL-3.0-only
"""真实云端批准、双 tsnet 流控制入口；本机只允许AST解析，不执行。"""
from __future__ import annotations
import argparse
import hashlib
import json
import os
import platform
import signal
from pathlib import Path
import secrets
import shutil
import subprocess
import time

from tailnet_stream_evidence import (
    SOURCE_PATHS, STAGES, TAILNET_METHOD, WIRE_METHODS,
    source_manifest, verify_log, verify_stages, verify_wire_source,
)

REQUIRED = {
    'tailnet_media_consent': {
        'tailnet_explicit_consent_rejection_cancel_and_fresh_retry',
        'tailnet_pending_expires_and_never_revives',
        'tailnet_live_lease_survives_initial_window_and_logout_revokes',
        'tailnet_stop_busy_retains_owner_until_cleanup_retry',
        'tailnet_online_without_listener_reports_service_unreachable',
    },
    'tailnet_media_control': {'tailnet_real_offer_pairing_bytes_and_generation_isolation'},
    'tailnet_media_faults': {
        'tailnet_missing_confirmation_and_unacknowledged_lease_expire',
        'tailnet_pending_and_accepted_eof_keep_distinct_terminal_states',
        'tailnet_wire_replay_spoofing_and_wrong_offer_are_rejected',
        'tailnet_netmap_peer_removal_revokes_without_waiting_for_heartbeat',
        'tailnet_one_sided_peer_removal_keeps_remote_lease_bounded',
    },
    'tailnet_media_transport': {
        'tailnet_approved_lease_six_channels_fin_and_revocation',
        'tailnet_approved_failure_releases_ports_and_old_lease_stays_revoked',
    },
}
TERMINAL_TESTS = {
    'tailnet_media::session::terminal::tests::' + name
    for name in [
        'pending_eof_before_expiry_is_expired',
        'pending_expiry_before_eof_keeps_reason_and_revision',
        'pending_native_close_and_cancel_errors_expire',
        'accepted_and_active_connection_failures_stay_closed',
        'explicit_terminal_states_survive_late_wire_failure',
        'pending_identity_and_protocol_failures_keep_their_reason',
    ]
}


def verify_tests(target: str, output: str, required: set[str], *, filtered: bool = False) -> None:
    verify_log(target, output, required, None if filtered else 0)


def main() -> None:
    p = argparse.ArgumentParser()
    p.add_argument('--oreach', type=Path, required=True)
    p.add_argument('--work', type=Path, required=True)
    p.add_argument('--oreach-sha', required=True)
    a = p.parse_args()
    if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted':
        raise SystemExit('只允许真正GitHub托管runner')
    if platform.system() != 'Linux':
        raise SystemExit('此入口使用GitHub hosted Ubuntu及Linux tsnet动态库')
    source, work = a.oreach.resolve(), a.work.resolve()
    if work.exists() or work.is_relative_to(source):
        raise SystemExit('--work必须是源码外全新目录')
    sha = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=source, text=True).strip()
    if sha != a.oreach_sha or len(sha) != 40:
        raise SystemExit('检出SHA与请求不符')
    if subprocess.check_output(['git', 'status', '--porcelain'], cwd=source, text=True).strip():
        raise SystemExit('云端必须使用已整合manifest/lock且干净的固定提交')
    work.mkdir(parents=True)
    evidence = work / 'evidence'
    evidence.mkdir()
    native = work / 'tsnet'
    shutil.copytree(source / 'engine/native/tsnet', native)
    shutil.copytree(source / 'tests/media/transport/tailnet_media_cloudcontrol', native / 'tailnetmediacloudcontrol')
    env = dict(os.environ, OREACH_MEDIA_CLOUD_ACK='hosted-runner', CI='true', CARGO_TERM_COLOR='never',
               CARGO_TARGET_DIR=str(work / 'target'), GOFLAGS='-mod=readonly -tags=ts_omit_logtail',
               GOTOOLCHAIN='local', CGO_ENABLED='1', RUST_BACKTRACE='1')
    env['OREACH_TSNET_TEST_AUTH_KEY'] = 'consent79-' + secrets.token_hex(32)
    ready, stop = work / 'ready.json', work / 'stop'
    env['OREACH_TSNET_CONTROL_READY'] = str(ready)
    env['OREACH_TSNET_CONTROL_STOP'] = str(stop)
    env['OREACH_TSNET_PEER_REMOVAL'] = str(work / 'remove-peer.json')
    result = {'status': 'running', 'oreach_sha': sha, 'run_id': env.get('GITHUB_RUN_ID'),
              'run_attempt': env.get('GITHUB_RUN_ATTEMPT'), 'checks': [],
              'media_presented': False, 'input_feedback_verified': False,
              'media_adapters': 'controlled_test_fixtures', 'stream_stages': STAGES}
    process = None
    control_log = None
    cargo = ['cargo', '+1.100.1', 'test', '--locked', '--manifest-path', str(source / 'engine/Cargo.toml'), '-p', 'oreach-core']

    def execute(name: str, command: list[str], cwd: Path, budget: int = 900) -> str:
        check = {'name': name, 'command': command, 'exit_code': None}
        result['checks'].append(check)
        path = evidence / (name + '.log')
        with path.open('w', encoding='utf-8') as log:
            job = subprocess.Popen(command, cwd=cwd, env=env, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
            try:
                check['exit_code'] = job.wait(timeout=budget)
            except subprocess.TimeoutExpired:
                os.killpg(job.pid, signal.SIGKILL)
                job.wait()
                check['timeout'] = True
                raise
        if check['exit_code']:
            raise RuntimeError(f'{name}失败，见{path.name}')
        return path.read_text(encoding='utf-8')

    try:
        go_version = execute('go-version', ['go', 'version'], source).strip()
        if not go_version.startswith('go version go1.27.1 '):
            raise RuntimeError('必须使用固定Go 1.27.1')
        execute('rust-version', ['rustc', '+1.100.1', '--version', '--verbose'], source)
        index_listing = subprocess.check_output(
            ['git', 'ls-files', '--stage', '--', *SOURCE_PATHS], cwd=source, text=True)
        result['source_sha256'], result['source_git_blobs'] = source_manifest(source, index_listing)
        verify_wire_source((source / 'tests/media/manager/stream_wire.rs').read_text(encoding='utf-8'))
        terminal_output = execute('tailnet-terminal-regressions', cargo + [
            '--lib', 'tailnet_media::session::terminal::tests::', '--', '--show-output', '--test-threads=1'
        ], source)
        verify_tests('tailnet-terminal-regressions', terminal_output, TERMINAL_TESTS, filtered=True)
        execute('compile', cargo + [item for target in [*REQUIRED, 'media_stream_wire']
                                   for item in ['--test', target]] + ['--no-run'], source)
        ordinary_output = execute('stream-wire-ordinary', cargo + [
            '--test', 'media_stream_wire', '--', '--skip', TAILNET_METHOD,
            '--show-output', '--test-threads=1',
        ], source)
        result['ordinary_wire'] = verify_log('stream-wire-ordinary', ordinary_output, WIRE_METHODS, 1)
        execute('native-build', ['go', 'build', '-trimpath', '-buildvcs=false', '-buildmode=c-shared', '-o', str(work / 'liboreach_tsnet.so'), '.'], native)
        env['OREACH_TSNET_TEST_LIBRARY'] = str(work / 'liboreach_tsnet.so')
        result['native_sha256'] = hashlib.sha256((work / 'liboreach_tsnet.so').read_bytes()).hexdigest()
        control_log = (evidence / 'testcontrol.log').open('w', encoding='utf-8')
        process = subprocess.Popen(['go', 'test', '-v', './tailnetmediacloudcontrol', '-run', '^TestTailnetMediaControl$', '-count=1', '-timeout=25m'], cwd=native, env=env, stdout=control_log, stderr=subprocess.STDOUT, start_new_session=True)
        deadline = time.monotonic() + 600
        while not ready.exists():
            if process.poll() is not None or time.monotonic() >= deadline:
                raise RuntimeError('真实testcontrol启动失败')
            time.sleep(0.1)
        env['OREACH_TSNET_TEST_CONTROL'] = json.loads(ready.read_text())['url']
        for target, required in REQUIRED.items():
            output = execute(target, cargo + ['--test', target, '--', '--include-ignored', '--show-output', '--test-threads=1'], source, 360)
            verify_tests(target, output, required)
        if process.poll() is not None:
            raise RuntimeError('双tsnet流控制执行前testcontrol已退出')
        stream_output = execute('stream-tailnet', cargo + [
            '--test', 'media_stream_wire', TAILNET_METHOD, '--', '--include-ignored',
            '--exact', '--show-output', '--test-threads=1',
        ], source, 360)
        result['stream_tailnet'] = verify_log('stream-tailnet', stream_output, {TAILNET_METHOD}, 3)
        result['stream_tailnet']['stages'] = verify_stages(stream_output)
        if process.poll() is not None:
            raise RuntimeError('双tsnet流控制执行期间testcontrol已退出')
        execute('go-mod-verify', ['go', 'mod', 'verify'], native)
        result['status'] = 'tailnet_consent_control_transport_passed'
    except Exception as error:
        result.update(status='failed', error=str(error))
        raise
    finally:
        if process is not None:
            stop.touch()
            try:
                result['testcontrol_exit_code'] = process.wait(timeout=30)
                if result['testcontrol_exit_code'] != 0:
                    result['status'] = 'failed'
            except subprocess.TimeoutExpired:
                os.killpg(process.pid, signal.SIGKILL)
                process.wait()
                result.update(status='failed', testcontrol_exit_code='timeout')
        if control_log is not None:
            control_log.close()
        for name in ['go.mod', 'go.sum']:
            if (native / name).read_bytes() != (source / 'engine/native/tsnet' / name).read_bytes():
                result.update(status='failed', error=f'{name}被改写')
        for path in evidence.glob('*.log'):
            text = path.read_text(encoding='utf-8')
            redacted = text.replace(env['OREACH_TSNET_TEST_AUTH_KEY'], '[REDACTED]')
            if redacted != text:
                path.write_text(redacted, encoding='utf-8')
        (evidence / 'result.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
        hashes = {f.name: hashlib.sha256(f.read_bytes()).hexdigest() for f in evidence.iterdir() if f.is_file()}
        (evidence / 'sha256.json').write_text(json.dumps(hashes, indent=2) + '\n', encoding='utf-8')
    if result['status'] == 'failed':
        raise SystemExit(1)
    print(evidence)


if __name__ == '__main__':
    main()
