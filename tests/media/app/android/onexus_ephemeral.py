#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""在 GitHub hosted Android 双端 job 中启动并清理一次性真实 Onexus 控制面。"""
import argparse
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import signal
import ssl
import subprocess
import sys
import time
import tomllib
from urllib.parse import urlsplit

from onexus_artifact_audit import (
    audit_artifacts, ensure_temp_boundary, redact_tree, secret_leak_count,
)

REPO = 'chenming0v0/Chenova-Onexus'
PIN_LOCK = Path(__file__).with_name('onexus-pin-lock.json')
CONTROL_URL = 'https://10.0.2.2:8443'
BOOTSTRAP_URL = 'https://127.0.0.1:8443'
SAN_IPS = ('10.0.2.2', '127.0.0.1')
SIGNAL_KILL = getattr(signal, 'SIGKILL', signal.SIGTERM)
ENV_NAMES = (
    'OREACH_MEDIA_CONTROL_URL',
    'CONTROL_PIN',
    'CONTROL_USER',
    'OREACH_MEDIA_TEST_PASSWORD',
)


def read_pin_lock(path=PIN_LOCK):
    value = json.loads(Path(path).read_text(encoding='utf-8'))
    if not isinstance(value, dict) or value.get('repo') != REPO:
        raise ValueError('invalid repository pin contract')
    revision = value.get('revision')
    if not isinstance(revision, str) or re.fullmatch(r'[0-9a-f]{40}', revision) is None:
        raise ValueError('invalid fixed source revision')
    if value.get('package') != 'onexus-server' or value.get('toolchain') != '1.100.1':
        raise ValueError('invalid Onexus package pin')
    return value


def verify_checkout(source_root, contract):
    source_root = Path(source_root).resolve()
    result = subprocess.run(
        ['git', '-C', str(source_root), 'rev-parse', 'HEAD'],
        check=True, capture_output=True, text=True,
    )
    if result.stdout.strip() != contract['revision']:
        raise ValueError('Onexus checkout does not match the fixed revision')
    verify_source_contract(source_root, contract)
    return source_root


def verify_source_contract(source_root, contract):
    source_root = Path(source_root)
    root_manifest = tomllib.loads((source_root / 'Cargo.toml').read_text(encoding='utf-8'))
    members = root_manifest.get('workspace', {}).get('members', [])
    workspace_package = root_manifest.get('workspace', {}).get('package', {})
    if 'server' not in members or workspace_package.get('rust-version') != contract['toolchain']:
        raise ValueError('fixed source has no server workspace member')
    server_manifest = tomllib.loads((source_root / 'server' / 'Cargo.toml').read_text(encoding='utf-8'))
    if server_manifest.get('package', {}).get('name') != contract['package']:
        raise ValueError('fixed source package name differs from pin contract')
    locked_revision = root_manifest['workspace']['dependencies']['ornova']['rev']
    lock = tomllib.loads((source_root / 'Cargo.lock').read_text(encoding='utf-8'))
    expected_source = (
        f'git+https://github.com/chenming0v0/Chenova-Ornova?rev={locked_revision}'
        f'#{locked_revision}'
    )
    if not any(
        package.get('name') == 'ornova' and package.get('source') == expected_source
        for package in lock.get('package', [])
    ):
        raise ValueError('fixed source Cargo.lock does not match its Ornova revision')
    return source_root


def onexus_init_args(binary, data_dir, cert_file, key_file):
    return [
        str(binary), 'init', '--data-dir', str(data_dir), '--url', CONTROL_URL,
        '--bind', '0.0.0.0:8443', '--tls-cert', str(cert_file), '--tls-key', str(key_file),
        '--registration', 'open', '--no-relay',
    ]


def onexus_serve_args(binary, config_file):
    return [str(binary), 'serve', '--config', str(config_file)]


def san_output_has_expected_ips(output):
    found = set(re.findall(r'IP Address:([0-9.]+)', output))
    return found == set(SAN_IPS)


def fingerprint_der(der):
    if not der:
        raise ValueError('empty certificate DER')
    return hashlib.sha256(der).hexdigest()


def healthy_response(status, payload):
    return (
        status == 200 and isinstance(payload, dict) and payload.get('status') == 'ok'
        and isinstance(payload.get('service_version'), str)
        and bool(payload['service_version']) and isinstance(payload.get('server_time'), int)
    )


def registered_response(status, payload, username):
    return (
        status == 201 and isinstance(payload, dict)
        and isinstance(payload.get('account_id'), str) and bool(payload['account_id'])
        and payload.get('username') == username
        and isinstance(payload.get('created_at'), int)
    )


def make_ephemeral_account():
    return 'ci_' + secrets.token_hex(8), secrets.token_urlsafe(32)


def mask_command(value):
    if not value or '\n' in value or '\r' in value:
        raise ValueError('invalid value for GitHub masking')
    return f'::add-mask::{value}'

def transfer_environment(env_file, values, emit=None):
    if set(values) != set(ENV_NAMES):
        raise ValueError('runtime environment contract is incomplete')
    for name in ENV_NAMES:
        value = values[name]
        if not isinstance(value, str) or not value or '\n' in value or '\r' in value:
            raise ValueError('invalid runtime environment value')
    for name in ENV_NAMES:
        command = mask_command(values[name])
        if emit is None:
            print(command, flush=True)
        else:
            emit(command)
    with Path(env_file).open('a', encoding='utf-8', newline='\n') as output:
        for name in ENV_NAMES:
            output.write(f'{name}={values[name]}\n')


def tls_json_request(url, method, cert_file, payload=None, timeout=5):
    endpoint = urlsplit(url)
    if endpoint.scheme != 'https' or endpoint.netloc != '127.0.0.1:8443':
        raise ValueError('bootstrap requests must use the private HTTPS loopback origin')
    context = ssl.create_default_context(cafile=str(cert_file))
    context.check_hostname = True
    context.verify_mode = ssl.CERT_REQUIRED
    expected = fingerprint_der(ssl.PEM_cert_to_DER_cert(Path(cert_file).read_text(encoding='ascii')))
    data = None if payload is None else json.dumps(payload, separators=(',', ':')).encode('utf-8')
    headers = {} if data is None else {'Content-Type': 'application/json'}
    connection = http.client.HTTPSConnection('127.0.0.1', 8443, context=context, timeout=timeout)
    try:
        connection.connect()
        if fingerprint_der(connection.sock.getpeercert(binary_form=True)) != expected:
            raise RuntimeError('bootstrap certificate DER pin mismatch')
        connection.request(method, endpoint.path, body=data, headers=headers)
        response = connection.getresponse()
        status, body = response.status, response.read()
    finally:
        connection.close()
    try:
        document = json.loads(body.decode('utf-8'))
    except (UnicodeError, ValueError):
        document = None
    return status, document


def wait_for_health(cert_file, timeout=60, request=tls_json_request,
                    pause=time.sleep, alive=lambda: True, clock=time.monotonic):
    deadline = clock() + timeout
    while clock() < deadline:
        if not alive():
            raise RuntimeError('Onexus exited before health readiness')
        try:
            status, payload = request(BOOTSTRAP_URL + '/v0/health', 'GET', cert_file)
        except (OSError, ValueError, http.client.HTTPException):
            status, payload = None, None
        if healthy_response(status, payload):
            return payload
        pause(1)
    raise RuntimeError('Onexus health check failed')


def write_status(evidence_root, update):
    root = Path(evidence_root)
    root.mkdir(parents=True, exist_ok=True)
    path = root / 'onexus-bootstrap-status.json'
    try:
        current = json.loads(path.read_text(encoding='utf-8'))
    except (OSError, ValueError):
        current = {'schema_version': 1, 'repository': REPO, 'status': 'pending'}
    current.update(update)
    path.write_text(json.dumps(current, indent=2) + '\n', encoding='utf-8')


def make_cert(cert_file, key_file, log_file):
    command = [
        'openssl', 'req', '-x509', '-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:prime256v1',
        '-sha256', '-days', '1', '-nodes', '-keyout', str(key_file), '-out', str(cert_file),
        '-subj', '/CN=10.0.2.2', '-addext', 'basicConstraints=critical,CA:FALSE',
        '-addext', 'keyUsage=critical,digitalSignature',
        '-addext', 'extendedKeyUsage=serverAuth',
        '-addext', 'subjectAltName=IP:10.0.2.2,IP:127.0.0.1',
    ]
    with Path(log_file).open('ab') as log:
        subprocess.run(command, check=True, stdout=log, stderr=subprocess.STDOUT)
    os.chmod(key_file, 0o600)
    os.chmod(cert_file, 0o600)
    result = subprocess.run(
        ['openssl', 'x509', '-in', str(cert_file), '-noout', '-ext', 'subjectAltName'],
        check=True, capture_output=True, text=True,
    )
    if not san_output_has_expected_ips(result.stdout):
        raise RuntimeError('temporary certificate IP SAN validation failed')
    for ip in SAN_IPS:
        subprocess.run(
            ['openssl', 'x509', '-in', str(cert_file), '-noout', '-checkip', ip],
            check=True, capture_output=True, text=True,
        )
    der = subprocess.run(
        ['openssl', 'x509', '-in', str(cert_file), '-outform', 'DER'],
        check=True, capture_output=True,
    ).stdout
    return fingerprint_der(der)


def _require_hosted():
    if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted':
        raise RuntimeError('ephemeral Onexus requires a GitHub-hosted runner')


def _private_values(private_root):
    values = [os.environ.get(name, '') for name in ENV_NAMES]
    values.append(CONTROL_URL)
    pointer = Path(private_root) / 'handoff-file.txt'
    if pointer.is_file():
        handoff = Path(pointer.read_text(encoding='utf-8').strip())
        if handoff.is_file():
            values.extend(
                line.rstrip('\r\n').split('=', 1)[1]
                for line in handoff.read_text(encoding='utf-8').splitlines()
                if '=' in line and line.split('=', 1)[0] in ENV_NAMES
            )
    return [value for value in values if value]


def clear_handoff_values(private_root):
    pointer = Path(private_root) / 'handoff-file.txt'
    if pointer.is_file():
        handoff = Path(pointer.read_text(encoding='utf-8').strip())
        if handoff.is_file():
            lines = handoff.read_text(encoding='utf-8').splitlines(keepends=True)
            handoff.write_text(
                ''.join(line for line in lines if line.split('=', 1)[0] not in ENV_NAMES),
                encoding='utf-8',
            )


def start_backend(args):
    _require_hosted()
    os.umask(0o077)
    runner_temp = Path(os.environ['RUNNER_TEMP']).resolve()
    evidence_root = Path(args.evidence_root).resolve()
    private_root = Path(args.private_root).resolve()
    if not ensure_temp_boundary(evidence_root, private_root, runner_temp):
        raise RuntimeError('private Onexus path and artifact path must be disjoint runner-temp children')
    if private_root.exists():
        raise RuntimeError('private Onexus path already exists')
    private_root.mkdir(mode=0o700, parents=False)
    os.chmod(private_root, 0o700)
    stage = 'pin_lock'
    status = {
        'schema_version': 1,
        'repository': REPO,
        'status': 'pending',
        'pinned_source_sha': None,
        'package': 'onexus-server',
        'relay_enabled': False,
        'private_temp_under_runner_temp': True,
    }
    write_status(evidence_root, status)
    username, password = make_ephemeral_account()
    for value in (CONTROL_URL, username, password):
        print(mask_command(value), flush=True)
    try:
        contract = read_pin_lock(args.pin_lock)
        status['pinned_source_sha'] = contract['revision']
        status['pin_lock_verified'] = True
        stage = 'checkout'
        source_root = verify_checkout(args.source_root, contract)
        binary = Path(args.binary).resolve()
        if not binary.is_file() or not os.access(binary, os.X_OK):
            raise RuntimeError('locked Onexus server binary is missing')
        status['checkout_verified'] = True
        status['binary_present'] = True
        stage = 'certificate'
        cert_file = private_root / 'bootstrap-cert.pem'
        key_file = private_root / 'bootstrap-key.pem'
        data_dir = private_root / 'onexus-data'
        config_file = data_dir / 'config.json'
        log_file = private_root / 'onexus-server.log'
        pin = make_cert(cert_file, key_file, log_file)
        print(mask_command(pin), flush=True)
        status['certificate_san_verified'] = True
        status['certificate_pin_computed_from_der'] = True
        stage = 'initialize'
        with log_file.open('ab') as log:
            subprocess.run(
                onexus_init_args(binary, data_dir, cert_file, key_file),
                check=True, cwd=source_root, stdin=subprocess.DEVNULL,
                stdout=log, stderr=subprocess.STDOUT,
            )
        stage = 'serve'
        with log_file.open('ab') as log:
            process = subprocess.Popen(
                onexus_serve_args(binary, config_file), cwd=source_root,
                stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT,
                start_new_session=True, close_fds=True,
            )
        pid_record = {'pid': process.pid, 'binary': str(binary)}
        try:
            (private_root / 'server-process.json').write_text(
                json.dumps(pid_record) + '\n', encoding='utf-8'
            )
        except OSError:
            _stop_child_process(process)
            raise
        status['service_started'] = True
        stage = 'health'
        health = wait_for_health(data_dir / 'tls-cert.pem', alive=lambda: process.poll() is None)
        status['service_started'] = True
        status['runner_tls_hostname_verified'] = True
        status['runner_tls_peer_der_pin_verified'] = True
        status['health_check'] = 'passed'
        status['service_version'] = health['service_version']
        write_status(evidence_root, {**status, 'stage': stage})
        stage = 'registration'
        result_status, result_body = tls_json_request(
            BOOTSTRAP_URL + '/v0/auth/register', 'POST',
            private_root / 'onexus-data' / 'tls-cert.pem',
            {'username': username, 'password': password},
        )
        if not registered_response(result_status, result_body, username):
            raise RuntimeError('real Onexus account registration failed')
        status['account_registration'] = 'passed'
        status['account_id_received'] = True
        values = {
            'OREACH_MEDIA_CONTROL_URL': CONTROL_URL,
            'CONTROL_PIN': pin,
            'CONTROL_USER': username,
            'OREACH_MEDIA_TEST_PASSWORD': password,
        }
        (private_root / 'handoff-file.txt').write_text(os.environ['GITHUB_ENV'], encoding='utf-8')
        transfer_environment(os.environ['GITHUB_ENV'], values)
        status['runtime_environment_transferred'] = True
        status['status'] = 'ready'
        status['stage'] = 'ready'
        write_status(evidence_root, status)
    except Exception:
        status.update(status='failed', failure_stage=stage)
        write_status(evidence_root, status)
        raise

def _stop_child_process(process, pause=time.sleep):
    for action, timeout in (('send_signal', signal.SIGINT), ('terminate', None), ('kill', None)):
        if process.poll() is not None:
            return True
        try:
            if action == 'send_signal':
                process.send_signal(timeout)
                wait_seconds = 8
            elif action == 'terminate':
                process.terminate()
                wait_seconds = 2
            else:
                process.kill()
                wait_seconds = 2
            process.wait(timeout=wait_seconds)
            return True
        except subprocess.TimeoutExpired:
            continue
        except OSError:
            if process.poll() is not None:
                return True
            pause(0.1)
    return process.poll() is not None


def process_is_running(pid, binary):
    cmdline = Path(f'/proc/{pid}/cmdline')
    try:
        data = cmdline.read_bytes().replace(b'\x00', b' ').decode('utf-8', errors='replace')
    except FileNotFoundError:
        return False
    argv = data.strip().split(' ')
    return bool(argv) and argv[0] == str(Path(binary).resolve()) and len(argv) > 1 and argv[1] == 'serve'

def _signal_process_group(pid, signum):
    if os.name == 'nt':
        os.kill(pid, signum)
    else:
        os.killpg(pid, signum)


def terminate_process_group(pid, binary, *, is_running=process_is_running,
                            send_signal=None, pause=time.sleep,
                            grace_seconds=8, terminate_seconds=2, poll_interval=0.1):
    if send_signal is None:
        send_signal = _signal_process_group
    if not is_running(pid, binary):
        return True
    try:
        send_signal(pid, signal.SIGINT)
    except ProcessLookupError:
        return True
    except OSError:
        return False
    for timeout, escalation in (
        (grace_seconds, signal.SIGTERM),
        (terminate_seconds, SIGNAL_KILL),
    ):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if not is_running(pid, binary):
                return True
            pause(poll_interval)
        try:
            send_signal(pid, escalation)
        except ProcessLookupError:
            return True
        except OSError:
            return False
    deadline = time.monotonic() + 2
    while time.monotonic() < deadline:
        if not is_running(pid, binary):
            return True
        pause(poll_interval)
    return not is_running(pid, binary)


def remove_private_tree(path, runner_temp):
    root = Path(path).resolve()
    temporary = Path(runner_temp).resolve()
    if root == temporary or not root.is_relative_to(temporary):
        raise ValueError('refusing to remove a path outside the private runner temp root')
    if root.exists():
        shutil.rmtree(root)
    return not root.exists()


def cleanup_backend(args):
    runner_temp = Path(os.environ.get('RUNNER_TEMP', Path(args.private_root).parent)).resolve()
    private_root = Path(args.private_root).resolve()
    evidence_root = Path(args.evidence_root).resolve()
    values = _private_values(private_root)
    if (private_root / 'bootstrap-cert.pem').is_file():
        try:
            values.append(fingerprint_der(subprocess.run(
                ['openssl', 'x509', '-in', str(private_root / 'bootstrap-cert.pem'), '-outform', 'DER'],
                check=True, capture_output=True,
            ).stdout))
        except (OSError, subprocess.CalledProcessError):
            pass
    stopped = True
    pid_record = private_root / 'server-process.json'
    if pid_record.is_file():
        try:
            info = json.loads(pid_record.read_text(encoding='utf-8'))
            stopped = terminate_process_group(int(info['pid']), str(info['binary']))
        except (OSError, ValueError, KeyError, TypeError):
            stopped = False
    no_residual = False
    try:
        redact_tree(private_root, values, text_only=True)
        no_residual = secret_leak_count(private_root, values, text_only=True) == 0
        clear_handoff_values(private_root)
    finally:
        try:
            removed = remove_private_tree(private_root, runner_temp)
        except (OSError, ValueError):
            removed = False
    passed = stopped and removed and no_residual
    write_status(evidence_root, {
        'cleanup_status': 'passed' if passed else 'failed',
        'service_process_stopped': stopped,
        'private_temp_removed': removed,
        'private_log_secret_scan_passed': no_residual,
    })
    return passed


def main():
    parser = argparse.ArgumentParser()
    sub = parser.add_subparsers(dest='command', required=True)
    verify = sub.add_parser('verify-source')
    verify.add_argument('--source-root', required=True)
    verify.add_argument('--evidence-root', required=True)
    start = sub.add_parser('start')
    start.add_argument('--source-root', required=True)
    start.add_argument('--binary', required=True)
    start.add_argument('--private-root', required=True)
    start.add_argument('--evidence-root', required=True)
    start.add_argument('--pin-lock', default=str(PIN_LOCK))
    cleanup = sub.add_parser('cleanup')
    cleanup.add_argument('--private-root', required=True)
    cleanup.add_argument('--evidence-root', required=True)
    audit = sub.add_parser('audit')
    audit.add_argument('--private-root', required=True)
    audit.add_argument('--evidence-root', required=True)
    audit.add_argument('--runner-temp', default=os.environ.get('RUNNER_TEMP', ''))
    args = parser.parse_args()
    try:
        if args.command == 'verify-source':
            _require_hosted()
            contract = read_pin_lock()
            verify_checkout(args.source_root, contract)
            write_status(args.evidence_root, {'pinned_source_sha': contract['revision'],
                         'package': contract['package'], 'source_contract': 'passed', 'stage': 'build_pending'})
            return 0
        if args.command == 'start':
            start_backend(args)
            print('ephemeral Onexus ready; TLS pin, health, registration and environment handoff verified')
            return 0
        if args.command == 'cleanup':
            return 0 if cleanup_backend(args) else 1
        _require_hosted()
        values = _private_values(args.private_root)
        result = audit_artifacts(args.evidence_root, args.private_root, args.runner_temp, values)
        if os.environ.get('GITHUB_OUTPUT'):
            with Path(os.environ['GITHUB_OUTPUT']).open('a', encoding='utf-8') as output:
                output.write(f"upload_safe={str(result['upload_safe']).lower()}\n")
        print(f"artifact-secret-audit={result['status']}")
        return 0 if result['status'] == 'passed' else 1
    except Exception as error:
        print(f'ephemeral Onexus {args.command} failed: {type(error).__name__}', file=sys.stderr)
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
