# SPDX-License-Identifier: AGPL-3.0-only
"""文件/文本 mock：失败、跳过、缺项和错误 APK 来源不得形成扫码通过证据。"""
import copy
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

from scan_contract import (APK_PATHS, COUNTS, ROOT, TEST_ROOT, apk_records, parse_instrumentation,
                           source_contract, verify_apks, write_junit)
from cloud_scan import Commands, MANIFEST, execute, seal
from scan_contract import dump


def transcript(contract, change=None, omit=None):
    lines = []
    for name, methods in contract['classes'].items():
        for method in methods:
            key = (name, method)
            if key == omit:
                continue
            for code in (1, change.get(key, 0) if change else 0):
                lines.extend([f'INSTRUMENTATION_STATUS: class={name}', f'INSTRUMENTATION_STATUS: test={method}',
                              f'INSTRUMENTATION_STATUS: numtests={contract["count"]}', f'INSTRUMENTATION_STATUS_CODE: {code}'])
    return '\n'.join(lines + ['INSTRUMENTATION_RESULT: stream=', f'OK ({contract["count"]} tests)', 'INSTRUMENTATION_CODE: -1', ''])


class ScanEvidenceTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.contract = source_contract()
        name = next(iter(cls.contract['classes']))
        cls.first = (name, cls.contract['classes'][name][0])

    def parse(self, text=None, stderr='', code=0):
        return parse_instrumentation(text if text is not None else transcript(self.contract), stderr, code, self.contract)

    def test_counts_are_derived_from_all_real_source_classes(self):
        self.assertEqual(23, self.contract['count'])
        self.assertEqual(sorted(COUNTS.values()), sorted(map(len, self.contract['classes'].values())))
        self.assertEqual([], self.parse()['problems'])

    def test_missing_test_is_rejected_even_with_ok_summary(self):
        self.assertIn('missing_or_extra_tests', self.parse(transcript(self.contract, omit=self.first))['problems'])

    def test_all_failure_ignore_assumption_codes_are_rejected(self):
        for code in (-1, -2, -3, -4, 2):
            with self.subTest(code=code):
                self.assertTrue(self.parse(transcript(self.contract, {self.first: code}))['problems'])

    def test_nonzero_exit_crash_and_missing_runner_completion_are_rejected(self):
        self.assertIn('instrumentation_exit_nonzero', self.parse(code=1)['problems'])
        self.assertIn('instrumentation_exit_nonzero', self.parse(code=None)['problems'])
        self.assertIn('runner_failure', self.parse(stderr='Process crashed')['problems'])
        self.assertIn('runner_did_not_complete', self.parse(transcript(self.contract).replace('INSTRUMENTATION_CODE: -1', ''))['problems'])

    def test_wrong_count_unknown_class_and_duplicate_execution_are_rejected(self):
        text = transcript(self.contract)
        for invalid in (text.replace('numtests=23', 'numtests=22'), text.replace('OK (23 tests)', 'OK (22 tests)'),
                        text.replace(self.first[0], self.first[0] + 'Unknown'), text + text):
            with self.subTest(invalid=invalid[-60:]):
                self.assertTrue(self.parse(invalid)['problems'])

    def test_finish_without_start_is_rejected(self):
        text = transcript(self.contract)
        end = text.index('INSTRUMENTATION_STATUS_CODE: 1') + len('INSTRUMENTATION_STATUS_CODE: 1')
        self.assertIn('missing_or_extra_tests', self.parse(text[end:])['problems'])

    def test_deleted_source_class_or_method_is_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for path in (ROOT / TEST_ROOT).glob('*Test.kt'):
                target = root / TEST_ROOT / path.name
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(path.read_bytes())
            path = root / TEST_ROOT / 'AndroidScanToolsTest.kt'
            path.write_text(path.read_text(encoding='utf-8').replace('@Test fun', 'fun', 1), encoding='utf-8')
            with self.assertRaisesRegex(ValueError, 'count_mismatch'):
                source_contract(root)
            path.unlink()
            with self.assertRaises(FileNotFoundError):
                source_contract(root)

    def test_apk_provenance_rejects_other_sha_run_attempt_contract_and_hash(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for role, relative in APK_PATHS.items():
                path = root / relative
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(('mock-apk-' + role).encode())
            identity = dict(repository='fixture/repo', source_sha='a' * 40, run_id='12', run_attempt='1')
            manifest = dict(schema_version=1, stage='scan-apks-built', **identity,
                            runner_environment='github-hosted', contract=self.contract, apks=apk_records(root))
            verify_apks(manifest, identity, root, self.contract)
            for key in (*identity, 'runner_environment', 'contract', 'apks'):
                bad = copy.deepcopy(manifest)
                bad[key] = 'wrong'
                with self.subTest(key=key), self.assertRaises(ValueError):
                    verify_apks(bad, identity, root, self.contract)
            (root / APK_PATHS['app']).write_bytes(b'changed')
            with self.assertRaisesRegex(ValueError, 'hash_mismatch'):
                verify_apks(manifest, identity, root, self.contract)

    def test_xml_cannot_report_missing_or_skipped_cases_as_success(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / 'scan.xml'
            result = self.parse(transcript(self.contract, {self.first: -3}))
            write_junit(path, result, result['problems'])
            tree = ET.parse(path)
            self.assertTrue(tree.findall('.//failure'))
            self.assertEqual(23, int(tree.find(".//testsuite[@name='AndroidScan']").get('tests')))

    def test_pending_and_failed_action_stay_failed_and_are_hashed(self):
        with tempfile.TemporaryDirectory() as temp:
            output = Path(temp)
            self.assertEqual(1, seal(output, 'success'))
            self.assertEqual('failed', json.loads((output / 'result.json').read_text())['status'])
            self.assertIn('scan-junit.xml', (output / 'SHA256SUMS').read_text())
            (output / 'result.json').write_text('{"status":"passed"}', encoding='utf-8')
            self.assertEqual(1, seal(output, 'failure'))

    def mock_execution(self, root, *, failed_command=None, fault=False, blocked=False, skipped=False):
        incoming, output = root / 'incoming', root / 'output'
        output.mkdir()
        info = dict(repository='fixture/repo', source_sha='a' * 40, run_id='12', run_attempt='1')
        for role, relative in APK_PATHS.items():
            path = incoming / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(('mock-apk-' + role).encode())
        (incoming / MANIFEST).parent.mkdir(parents=True, exist_ok=True)
        dump(incoming / MANIFEST, dict(schema_version=1, stage='scan-apks-built', **info,
             runner_environment='github-hosted', contract=self.contract, apks=apk_records(incoming)))
        dump(output / 'collection-state.json', dict(**info, status='pending'))
        ready = dict(**info, status='blocked' if blocked else 'ready', reason='injected_fixture',
                     execution='github-hosted', boot_id='mock-boot')
        def readiness(identity, path, timeout):
            path.mkdir()
            dump(path / 'result.json', ready)
            return ready
        text = transcript(self.contract, {self.first: -3} if skipped else None)
        calls = []
        def adb(commands, label, *args, timeout=60):
            calls.append(label)
            content = {'clear-app': 'Success\n', 'instrumentation': text, 'final-boot-id': 'mock-boot\n',
                       'logcat': 'ActivityManager: ANR in com.android.systemui\n' if fault else 'injected mock log\n'}.get(label, '')
            stdout, stderr = label + '.stdout.txt', label + '.stderr.txt'
            (output / stdout).write_text(content, encoding='utf-8')
            (output / stderr).write_text('', encoding='utf-8')
            code = 1 if label == failed_command else 0
            commands.records.append(dict(label=label, argv=['injected-mock', *args], stdout=stdout, stderr=stderr, returncode=code))
            dump(output / 'commands.json', commands.records)
            return code
        env = {'GITHUB_REPOSITORY': info['repository'], 'GITHUB_SHA': info['source_sha'],
               'GITHUB_RUN_ID': info['run_id'], 'GITHUB_RUN_ATTEMPT': info['run_attempt']}
        with patch.dict(os.environ, env), patch('cloud_scan.identity', return_value=info), \
                patch('cloud_scan.check_device', side_effect=readiness), \
                patch.object(Commands, 'adb', adb), patch('subprocess.run') as real_process:
            code = execute(incoming, output, 'emulator-5554')
            real_process.assert_not_called()
        return code, output, calls

    def test_injected_complete_execution_requires_logs_at_sealing(self):
        with tempfile.TemporaryDirectory() as temp:
            code, output, calls = self.mock_execution(Path(temp))
            self.assertEqual(0, code)
            self.assertLess(calls.index('logcat-clear'), calls.index('install-app'))
            self.assertEqual(0, seal(output, 'success'))
            (output / 'instrumentation.stdout.txt').unlink()
            self.assertEqual(1, seal(output, 'success'))

    def test_setup_readiness_collection_and_system_faults_preserve_failure(self):
        for fixture in ({'failed_command': 'install-app'}, {'failed_command': 'logcat'}, {'fault': True},
                        {'blocked': True}, {'skipped': True}):
            with self.subTest(fixture=fixture), tempfile.TemporaryDirectory() as temp:
                code, output, calls = self.mock_execution(Path(temp), **fixture)
                self.assertEqual(1, code)
                self.assertEqual(1, seal(output, 'failure'))
                result = json.loads((output / 'result.json').read_text(encoding='utf-8'))
                self.assertEqual('failed', result['status'])
                self.assertTrue(ET.parse(output / 'scan-junit.xml').findall('.//failure'))
                self.assertIn('result.json', (output / 'SHA256SUMS').read_text())
                if fixture.get('blocked') or fixture.get('failed_command') == 'install-app':
                    self.assertNotIn('instrumentation', calls)
                    self.assertEqual('not_run', result['camera_result'])
                    self.assertEqual('not_run', result['picker_result'])
                if fixture.get('failed_command') == 'install-app':
                    self.assertIn('logcat', calls)

    def test_passed_word_without_real_records_is_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            output = Path(temp)
            (output / 'result.json').write_text('{"status":"passed"}', encoding='utf-8')
            self.assertEqual(1, seal(output, 'success'))

    def test_local_execution_is_blocked_before_subprocess(self):
        with tempfile.TemporaryDirectory() as temp, patch.dict(os.environ, {'GITHUB_ACTIONS': 'false'}), patch('subprocess.run') as run:
            with self.assertRaisesRegex(RuntimeError, 'github_hosted_linux_required'):
                execute(Path(temp), Path(temp) / 'out', 'emulator-5554')
            with self.assertRaisesRegex(RuntimeError, 'github_hosted_linux_required'):
                Commands(Path(temp), 'emulator-5554').adb('blocked', 'get-state')
            run.assert_not_called()


if __name__ == '__main__':
    unittest.main()
