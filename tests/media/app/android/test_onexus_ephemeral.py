# SPDX-License-Identifier: AGPL-3.0-only
"""标准库文件 fixture：不启动 Onexus、TLS server、Android 或媒体。"""
import hashlib
import io
import json
import os
from pathlib import Path
import re
import tarfile
import tempfile
import unittest

import onexus_ephemeral as backend
from onexus_artifact_audit import audit_artifacts, secret_leak_count

ROOT = Path(__file__).resolve().parents[4]


class EphemeralOnexusFixtures(unittest.TestCase):
    def test_pin_lock_matches_workflow_exact_checkout(self):
        contract = backend.read_pin_lock()
        self.assertEqual(contract['repo'], 'chenming0v0/Chenova-Onexus')
        self.assertEqual(contract['revision'], '97058ed969eab0efbcc10774d03eb8497d57fac6')
        self.assertEqual(contract['package'], 'onexus-server')
        self.assertEqual(contract['toolchain'], '1.100.1')
        workflow = (ROOT / '.github/workflows/media-control2.yml').read_text(encoding='utf-8')
        self.assertEqual(workflow.count(f"ref: {contract['revision']}"), 1)
        self.assertIn('cargo +1.100.1 build --locked --release', workflow)
        self.assertIn('--bin onexus-server', workflow)

    def test_server_init_and_serve_arguments_are_real_and_relay_off(self):
        init = backend.onexus_init_args('/tmp/onexus-server', '/tmp/data', '/tmp/cert', '/tmp/key')
        self.assertEqual(init[1:], [
            'init', '--data-dir', '/tmp/data', '--url', 'https://10.0.2.2:8443',
            '--bind', '0.0.0.0:8443', '--tls-cert', '/tmp/cert', '--tls-key', '/tmp/key',
            '--registration', 'open', '--no-relay',
        ])
        self.assertNotIn('--relay-ip', init)
        serve = backend.onexus_serve_args('/tmp/onexus-server', '/tmp/data/config.json')
        self.assertEqual(serve, ['/tmp/onexus-server', 'serve', '--config', '/tmp/data/config.json'])

    def test_certificate_ip_san_and_der_pin_fixtures(self):
        san = 'X509v3 Subject Alternative Name:\n    IP Address:10.0.2.2, IP Address:127.0.0.1'
        self.assertTrue(backend.san_output_has_expected_ips(san))
        self.assertFalse(backend.san_output_has_expected_ips('IP Address:10.0.2.2'))
        der = b'fixture certificate DER bytes'
        self.assertEqual(backend.fingerprint_der(der), hashlib.sha256(der).hexdigest())
        self.assertEqual(len(backend.fingerprint_der(der)), 64)
        self.assertTrue(backend.mask_command('a' * 64).startswith('::add-mask::'))

    def test_random_account_and_masked_environment_file_handoff(self):
        first = backend.make_ephemeral_account()
        second = backend.make_ephemeral_account()
        for username, password in (first, second):
            self.assertRegex(username, r'^ci_[a-f0-9]{16}$')
            self.assertGreaterEqual(len(password), 32)
            self.assertRegex(password, r'^[A-Za-z0-9_-]+$')
        self.assertNotEqual(first, second)
        values = {
            'OREACH_MEDIA_CONTROL_URL': backend.CONTROL_URL,
            'CONTROL_PIN': 'a' * 64,
            'CONTROL_USER': first[0],
            'OREACH_MEDIA_TEST_PASSWORD': first[1],
        }
        with tempfile.TemporaryDirectory() as directory:
            env_file = Path(directory) / 'github-env'
            masks = []
            backend.transfer_environment(env_file, values, emit=masks.append)
            self.assertEqual(masks, [backend.mask_command(values[name]) for name in backend.ENV_NAMES])
            self.assertEqual(env_file.read_text(encoding='utf-8').splitlines(), [
                f'{name}={values[name]}' for name in backend.ENV_NAMES
            ])
            self.assertFalse((Path(directory) / 'account.json').exists())

    def test_health_and_registration_positive_and_failure_responses(self):
        health = {'status': 'ok', 'service_version': '0.1.0', 'server_time': 1}
        self.assertTrue(backend.healthy_response(200, health))
        self.assertFalse(backend.healthy_response(503, health))
        self.assertFalse(backend.healthy_response(200, {'status': 'starting'}))
        self.assertFalse(backend.healthy_response(200, {'status': 'ok'}))
        username = 'ci_' + 'b' * 16
        registration = {'account_id': 'a' * 32, 'username': username, 'created_at': 1}
        self.assertTrue(backend.registered_response(201, registration, username))
        self.assertFalse(backend.registered_response(409, registration, username))
        self.assertFalse(backend.registered_response(201, registration, 'ci_' + 'c' * 16))
        self.assertFalse(backend.registered_response(201, {'error': 'invalid'}, username))

    def test_tls_bootstrap_context_keeps_chain_and_hostname_checks_enabled(self):
        source = Path(backend.__file__).read_text(encoding='utf-8')
        self.assertIn('ssl.create_default_context(cafile=str(cert_file))', source)
        self.assertIn('context.check_hostname = True', source)
        self.assertIn('context.verify_mode = ssl.CERT_REQUIRED', source)
        self.assertNotIn('CERT_NONE', source)

    def test_process_cleanup_escalates_and_removes_only_private_temp_tree(self):
        calls = []
        running = iter((True, False))
        stopped = backend.terminate_process_group(
            321, '/tmp/onexus-server',
            is_running=lambda pid, binary: next(running),
            send_signal=lambda pgid, signum: calls.append(signum),
            pause=lambda delay: None, grace_seconds=0, terminate_seconds=0, poll_interval=0,
        )
        self.assertTrue(stopped)
        self.assertEqual(calls, [backend.signal.SIGINT, backend.signal.SIGTERM, backend.SIGNAL_KILL])
        with tempfile.TemporaryDirectory() as directory:
            runner_temp = Path(directory) / 'runner-temp'
            private = runner_temp / 'android-host-pair-onexus'
            private.mkdir(parents=True)
            (private / 'tls-key.pem').write_text('ephemeral key', encoding='utf-8')
            (private / 'onexus.sqlite3').write_bytes(b'ephemeral database')
            self.assertTrue(backend.remove_private_tree(private, runner_temp))
            self.assertFalse(private.exists())
            outside = Path(directory) / 'outside'
            outside.mkdir()
            with self.assertRaises(ValueError):
                backend.remove_private_tree(outside, runner_temp)

    def test_artifact_audit_redacts_nested_logs_and_tar_members(self):
        secrets = ['https://10.0.2.2:8443', 'a' * 64, 'ci_' + 'b' * 16, 'p' * 40]
        with tempfile.TemporaryDirectory() as directory:
            runner_temp = Path(directory) / 'runner-temp'
            evidence = runner_temp / 'android-host-pair-evidence'
            private = runner_temp / 'android-host-pair-onexus'
            case = evidence / 'real-case'
            case.mkdir(parents=True)
            private.mkdir(parents=True)
            (private / 'tls-key.pem').write_text('private fixture', encoding='utf-8')
            (private / 'onexus.sqlite3').write_bytes(b'private fixture')
            (case / 'runner.log').write_text('failure: ' + ' '.join(secrets), encoding='utf-8')
            (case / 'fixture.png').write_bytes(b'fixture-pixels')
            archive_path = case / 'host-files.tar'
            member_data = json.dumps({'trace': ' '.join(secrets)}).encode('utf-8')
            with tarfile.open(archive_path, 'w') as archive:
                info = tarfile.TarInfo('files/media-fixture/session.json')
                info.size = len(member_data)
                archive.addfile(info, io.BytesIO(member_data))
                safe = tarfile.TarInfo('files/media-evidence/app/image.png')
                safe.size = len(b'pixels')
                archive.addfile(safe, io.BytesIO(b'pixels'))
            (case / 'SHA256SUMS').write_text('stale  runner.log\n', encoding='utf-8')

            result = audit_artifacts(evidence, private, runner_temp, secrets)
            self.assertEqual(result['status'], 'passed')
            self.assertGreater(result['redacted_file_count'], 0)
            self.assertEqual(result['residual_secret_file_count'], 0)
            self.assertEqual(secret_leak_count(evidence, secrets), 0)
            self.assertEqual((case / 'fixture.png').read_bytes(), b'fixture-pixels')
            with tarfile.open(archive_path, 'r:*') as archive:
                self.assertEqual(set(archive.getnames()), {
                    'files/media-fixture/session.json', 'files/media-evidence/app/image.png'
                })
                contents = archive.extractfile('files/media-fixture/session.json').read()
                self.assertNotIn(secrets[0].encode(), contents)
                self.assertEqual(archive.extractfile('files/media-evidence/app/image.png').read(), b'pixels')
            manifest = (case / 'SHA256SUMS').read_text(encoding='utf-8')
            self.assertIn(hashlib.sha256(archive_path.read_bytes()).hexdigest(), manifest)
            self.assertFalse((evidence / 'tls-key.pem').exists())
            self.assertFalse((evidence / 'onexus.sqlite3').exists())

    def test_artifact_audit_rejects_private_files_inside_upload_tree(self):
        with tempfile.TemporaryDirectory() as directory:
            runner_temp = Path(directory) / 'runner-temp'
            evidence = runner_temp / 'evidence'
            private = runner_temp / 'private'
            evidence.mkdir(parents=True)
            private.mkdir()
            (evidence / 'tls-key.pem').write_text('fixture', encoding='utf-8')
            result = audit_artifacts(evidence, private, runner_temp, [])
            self.assertEqual(result['status'], 'failed')
            self.assertTrue(result['upload_safe'])
            self.assertEqual(result['forbidden_private_file_count'], 0)
            self.assertEqual(result['removed_private_file_count'], 1)
            self.assertFalse((evidence / 'tls-key.pem').exists())

    def test_artifact_audit_redacts_session_tokens_and_private_config_paths(self):
        token = 'a1_' + 'A' * 43
        with tempfile.TemporaryDirectory() as directory:
            runner_temp = Path(directory) / 'runner-temp'
            evidence = runner_temp / 'evidence'
            private = runner_temp / 'private'
            nested = evidence / 'nested'
            onexus_data = evidence / 'onexus-data'
            nested.mkdir(parents=True)
            onexus_data.mkdir()
            private.mkdir()
            log = nested / 'host-logcat.txt'
            log.write_text('authorization=' + token, encoding='utf-8')
            (onexus_data / 'config.json').write_text('{"https_origin":"private"}', encoding='utf-8')
            result = audit_artifacts(evidence, private, runner_temp, [])
            self.assertEqual(result['status'], 'failed')
            self.assertTrue(result['upload_safe'])
            self.assertEqual(result['removed_private_file_count'], 1)
            self.assertFalse((onexus_data / 'config.json').exists())
            self.assertNotIn(token, log.read_text(encoding='utf-8'))
            self.assertEqual(secret_leak_count(evidence, [token]), 0)

    def test_helper_sources_parse_without_running_services(self):
        for name in ('onexus_ephemeral.py', 'onexus_artifact_audit.py', 'cloud_pair.py'):
            compile((Path(__file__).parent / name).read_text(encoding='utf-8'), name, 'exec')
        self.assertEqual(re.fullmatch(r'[0-9a-f]{40}', backend.read_pin_lock()['revision']).group(0),
                         backend.read_pin_lock()['revision'])


if __name__ == '__main__':
    unittest.main()
