# SPDX-License-Identifier: AGPL-3.0-only
"""纯 Python 文件/数据回归：必测名单、私有导出和真实媒体证据拒绝门禁。"""
import ast
import copy
from pathlib import Path
import re
import unittest
from cached_restart_evidence import CHECKS, ROOT, verify_native
from client_stream_exports import CLIENT, CLIENT_STREAM_V2, check_symbols
from run_restart_cloud import RESTART_TESTS


def fixture():
    source = {'source_sha': 'a' * 40, 'run_id': '100', 'run_attempt': '2',
              'runtime_sha256': {'oreach_media_client.dll': 'b' * 64, 'sunshine.exe': 'c' * 64},
              'source_sha256': {'test-source': 'd' * 64}}
    checks = {name: True for name in CHECKS}
    for name, code in (('changed_offer', -19), ('host_revoked_cached_pair', -16),
                       ('changed_tls_certificate', -19), ('cancel_in_https_serverinfo', -22)):
        checks[name] = {'code': code}
    record = {**copy.deepcopy(source), 'status': 'passed', 'kind': 'real-native-cached-restart',
              'checks': checks, 'pin_submissions': 1, 'streams': [],
              'cleanup': dict(client_closed=True, host_exited=True, host_reader_joined=True)}
    for revision, bitrate in enumerate((8000, 14000, 8000), 1):
        record['streams'].append({'revision': revision, 'requested_bitrate_kbps': bitrate,
            'native_handle': revision, 'received_access_units': 1,
            'first_access_unit': {'bytes': 8, 'sha256': 'e' * 64},
            'context': {'session_id': 'model-only'}, 'endpoint': {'base_port': 47989}})
    return record, source


class RestartCloudTests(unittest.TestCase):
    def test_exact_six_checks_three_handles_and_one_pin(self):
        record, source = fixture()
        result = verify_native(record, source)
        self.assertEqual(result['streams'], 3)
        self.assertEqual(len(result['checks']), 6)
        self.assertFalse(result['platform_decode_present'])

    def test_source_run_attempt_binary_and_source_hash_mismatch_fail(self):
        for key in fixture()[1]:
            with self.subTest(key=key):
                record, source = fixture()
                record[key] = 'wrong'
                with self.assertRaises(ValueError):
                    verify_native(record, source)

    def test_missing_skipped_failed_and_incomplete_native_evidence_fail(self):
        mutations = [
            lambda r: r.update(status='skipped'),
            lambda r: r.update(pin_submissions=2),
            lambda r: r['checks'].pop('host_revoked_cached_pair'),
            lambda r: r['checks'].update(cancel_in_https_serverinfo={'code': -16}),
            lambda r: r['checks'].update(one_pair_two_new_native_restarts=False),
            lambda r: r['streams'].pop(),
            lambda r: r['streams'][1].update(native_handle=1),
            lambda r: r['streams'][1].update(requested_bitrate_kbps=8000),
            lambda r: r['streams'][2].update(received_access_units=0),
            lambda r: r['streams'][2].pop('first_access_unit'),
            lambda r: r['streams'][1].update(context={'session_id': 'other'}),
            lambda r: r['streams'][1].update(endpoint={'base_port': 50000}),
            lambda r: r['cleanup'].update(host_reader_joined=False),
        ]
        for index, mutate in enumerate(mutations):
            with self.subTest(case=index):
                record, source = fixture()
                mutate(record)
                with self.assertRaises(ValueError):
                    verify_native(record, source)

    def test_private_export_is_separate_and_legacy_still_loads(self):
        self.assertEqual(len(CLIENT), 11)
        self.assertFalse(CLIENT & CLIENT_STREAM_V2)
        self.assertEqual(check_symbols(CLIENT, legacy=True)['private_stream_v2'], [])
        self.assertEqual(len(check_symbols(CLIENT | CLIENT_STREAM_V2)['private_stream_v2']), 1)
        for exports, legacy in ((CLIENT, False), (CLIENT | CLIENT_STREAM_V2, True),
                                ((CLIENT | CLIENT_STREAM_V2) - {'oreach_media_client_stop_v1'}, False)):
            with self.assertRaises(ValueError):
                check_symbols(exports, legacy=legacy)

    def test_actual_rust_target_keeps_twelve_methods_and_fresh_approval(self):
        source = (ROOT / 'tests/media/protocol/cached_restart.rs').read_text(encoding='utf-8')
        methods = set(re.findall(r'#\[test\]\s*fn (\w+)\(', source))
        self.assertEqual(methods, RESTART_TESTS)
        self.assertEqual(len(methods), 12)
        self.assertNotIn('#[ignore', source)
        self.assertIn('h.client.start(fresh, operation(4).context)', source)
        cargo = (ROOT / 'engine/media-client/Cargo.toml').read_text(encoding='utf-8')
        self.assertIn('name = "stream_restart"', cargo)
        self.assertIn('name = "native_loading"', cargo)

    def test_cmake_driver_and_hosted_workflow_bind_real_targets(self):
        cmake = (ROOT / 'tests/media/protocol/CMakeLists.txt').read_text(encoding='utf-8')
        self.assertIn('foreach(target IN ITEMS oreach_restart_mock oreach_restart_legacy)', cmake)
        self.assertIn('OREACH_TEST_LEGACY_ONLY=1', cmake)
        self.assertNotIn('install(TARGETS oreach_restart_', cmake)
        driver = (ROOT / 'tests/media/protocol/run_restart_cloud.py').read_text(encoding='utf-8')
        ast.parse(driver)
        for name in ('OREACH_RESTART_MOCK_LIBRARY', 'OREACH_RESTART_LEGACY_LIBRARY',
                     'OREACH_PROTOCOL_LIBRARY', 'OREACH_WINDOWS_MEDIA_LIBRARY',
                     "'native_loading'", "'stream_restart'", 'test_summary(log, required)', 'verify(bundle)'):
            self.assertIn(name, driver)
        workflow = (ROOT / '.github/workflows/media-control2.yml').read_text(encoding='utf-8')
        for name in ('test_stream_restart.py', 'test_restart_cloud.py', 'run_restart_cloud.py',
                     'cached_restart_cloud.py run', 'cached_restart_cloud.py verify',
                     "if ($env:CACHED_RESTART_TEST -ne 'success')", 'path: build/media-cached-restart-evidence/'):
            self.assertIn(name, workflow)
        self.assertLess(workflow.index('id: bundle-preparation'), workflow.index('id: cached-restart-test'))
        cloud = (ROOT / 'tests/media/protocol/cached_restart_cloud.py').read_text(encoding='utf-8')
        self.assertIn('inputs(args, full=True)', cloud)
        self.assertIn("shutil.copy2(raw / 'evidence.json', output / 'evidence.json')", cloud)
        self.assertNotIn('shutil.copytree', cloud)
        self.assertIn('checksums(output)', cloud)


if __name__ == '__main__':
    unittest.main(verbosity=2)
