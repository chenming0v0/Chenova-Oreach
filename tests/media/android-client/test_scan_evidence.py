# SPDX-License-Identifier: AGPL-3.0-only
"""文件/文本 mock：失败、跳过、缺项和设备故障必须传播到扫码结果。"""
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

from cloud_scan import Commands, ROOT, SCAN_CLASSES, execute, record_workflow_failure
from instrumentation_contract import source_contract
from scan_contract import parse_instrumentation, write_junit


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
        cls.contract = source_contract(ROOT, SCAN_CLASSES)
        name = next(iter(cls.contract['classes']))
        cls.first = (name, cls.contract['classes'][name][0])

    def parse(self, text=None, stderr='', code=0):
        return parse_instrumentation(text if text is not None else transcript(self.contract), stderr, code)

    def test_counts_are_derived_from_all_real_source_classes(self):
        self.assertEqual(self.contract['count'], self.parse()['passed_count'])
        self.assertEqual([], self.parse()['problems'])

    def test_missing_test_is_rejected_even_with_ok_summary(self):
        self.assertIn('summary_count_mismatch', self.parse(transcript(self.contract, omit=self.first))['problems'])

    def test_all_failure_ignore_assumption_codes_are_rejected(self):
        for code in (-1, -2, -3, -4, 2):
            with self.subTest(code=code):
                self.assertTrue(self.parse(transcript(self.contract, {self.first: code}))['problems'])

    def test_nonzero_exit_crash_and_missing_runner_completion_are_rejected(self):
        self.assertIn('instrumentation_exit_nonzero', self.parse(code=1)['problems'])
        self.assertIn('instrumentation_exit_nonzero', self.parse(code=None)['problems'])
        self.assertIn('runner_failure', self.parse(stderr='Process crashed')['problems'])
        self.assertIn('runner_did_not_complete', self.parse(transcript(self.contract).replace('INSTRUMENTATION_CODE: -1', ''))['problems'])

    def test_wrong_count_and_duplicate_execution_are_rejected(self):
        count = self.contract['count']
        text = transcript(self.contract)
        for invalid, reason in ((text.replace(f'numtests={count}', 'numtests=0'), 'reported_test_count_mismatch'),
                                (text.replace(f'OK ({count} tests)', 'OK (0 tests)'), 'summary_count_mismatch'),
                                (text + text, 'duplicate_start:' + '#'.join(self.first))):
            with self.subTest(reason=reason):
                self.assertIn(reason, self.parse(invalid)['problems'])

    def test_finish_without_start_is_rejected(self):
        text = transcript(self.contract)
        end = text.index('INSTRUMENTATION_STATUS_CODE: 1') + len('INSTRUMENTATION_STATUS_CODE: 1')
        self.assertIn('missing_or_extra_tests', self.parse(text[end:])['problems'])

    def test_xml_cannot_report_missing_or_skipped_cases_as_success(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / 'scan.xml'
            result = self.parse(transcript(self.contract, {self.first: -3}))
            write_junit(path, result, result['problems'])
            tree = ET.parse(path)
            self.assertIsNotNone(tree.find(".//testsuite[@name='AndroidScan']/testcase/failure"))
            self.assertIsNotNone(tree.find(".//testsuite[@name='ScanRun']/testcase/failure"))

    def mock_execution(self, root, *, failed_command=None, fault=False, blocked=False, text=None, boot='mock-boot'):
        incoming, output = root / 'incoming', root / 'output'
        ready = dict(status='blocked' if blocked else 'ready', reason='injected_fixture', boot_id='mock-boot')
        if text is None:
            text = transcript(self.contract)
        calls = []
        def adb(commands, label, *args, timeout=60):
            calls.append(label)
            content = {'clear-app': 'Success\n', 'instrumentation': text, 'final-boot-id': boot,
                       'logcat': 'ActivityManager: ANR in com.android.systemui\n' if fault else 'injected mock log\n'}.get(label, '')
            stdout, stderr = label + '.stdout.txt', label + '.stderr.txt'
            (output / stdout).write_text(content, encoding='utf-8')
            (output / stderr).write_text('', encoding='utf-8')
            code = 1 if label == failed_command else 0
            return code
        env = {'GITHUB_REPOSITORY': 'fixture/repo', 'GITHUB_SHA': 'a' * 40,
               'GITHUB_RUN_ID': '12', 'GITHUB_RUN_ATTEMPT': '1'}
        with patch.dict(os.environ, env), patch('cloud_scan.require_hosted'), \
                patch('cloud_scan.check_device', return_value=ready), \
                patch.object(Commands, 'adb', adb), patch('subprocess.run') as real_process:
            code = execute(incoming, output, 'emulator-5554')
            real_process.assert_not_called()
        return code, output, calls

    def test_complete_execution_records_camera_and_picker(self):
        with tempfile.TemporaryDirectory() as temp:
            code, output, calls = self.mock_execution(Path(temp))
            self.assertEqual(code, 0)
            self.assertLess(calls.index('logcat-clear'), calls.index('install-app'))
            state = json.loads((output / 'result.json').read_text())
            self.assertEqual((state['status'], state['camera_result'], state['picker_result']), ('passed',) * 3)
            self.assertFalse(ET.parse(output / 'scan-junit.xml').findall('.//failure'))

    def test_setup_readiness_collection_and_system_faults_preserve_failure(self):
        cases = [({'failed_command': 'install-app'}, 'device_command_failed:install-app'),
                 ({'failed_command': 'logcat'}, 'collection_failed:logcat'),
                 ({'fault': True}, 'system_or_product_fault_during_scan'),
                 ({'boot': 'new-boot'}, 'device_rebooted_during_scan'),
                 ({'blocked': True}, 'device_not_ready:injected_fixture'),
                 ({'text': transcript(self.contract, {self.first: -3})}, 'test_failed_or_skipped:' + '#'.join(self.first) + ':-3'),
                 ({'text': 'passed'}, 'missing_or_extra_tests')]
        for fixture, reason in cases:
            with self.subTest(reason=reason), tempfile.TemporaryDirectory() as temp:
                code, output, calls = self.mock_execution(Path(temp), **fixture)
                self.assertEqual(code, 1)
                result = json.loads((output / 'result.json').read_text(encoding='utf-8'))
                self.assertEqual(result['status'], 'failed')
                self.assertIn(reason, result['problems'])
                self.assertTrue(ET.parse(output / 'scan-junit.xml').findall('.//failure'))
                if fixture.get('blocked') or fixture.get('failed_command') == 'install-app':
                    self.assertNotIn('instrumentation', calls)
                    self.assertEqual((result['camera_result'], result['picker_result']), ('not_run', 'not_run'))
                if fixture.get('failed_command') == 'install-app':
                    self.assertIn('logcat', calls)

    def test_partial_scan_with_consistent_runner_counts_is_rejected(self):
        for name, methods in self.contract['classes'].items():
            remaining = dict(self.contract['classes'])
            del remaining[name]
            text = transcript(dict(classes=remaining, count=self.contract['count'] - len(methods)))
            with self.subTest(name=name), tempfile.TemporaryDirectory() as temp:
                code, output, _ = self.mock_execution(Path(temp), text=text)
                self.assertEqual(code, 1)
                problems = json.loads((output / 'result.json').read_text())['problems']
                self.assertIn('required_scan_test_missing:' + name + '#' + methods[0], problems)

    def test_emulator_action_failure_is_reported_in_json_and_junit(self):
        for filename, status in [('collection-state.json', 'pending'), ('result.json', 'passed')]:
            with self.subTest(status=status), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                (root / filename).write_text(json.dumps(dict(status=status)), encoding='utf-8')
                record_workflow_failure(root)
                self.assertEqual(json.loads((root / 'result.json').read_text())['status'], 'failed')
                failure = ET.parse(root / 'scan-junit.xml').find(".//testsuite[@name='ScanRun']/testcase/failure")
                self.assertEqual(failure.text, 'workflow_or_scan_incomplete')

    def test_local_execution_is_blocked_before_subprocess(self):
        with tempfile.TemporaryDirectory() as temp, patch.dict(os.environ, {'GITHUB_ACTIONS': 'false'}), patch('subprocess.run') as run:
            with self.assertRaisesRegex(RuntimeError, 'github_hosted_linux_required'):
                execute(Path(temp), Path(temp) / 'out', 'emulator-5554')
            with self.assertRaisesRegex(RuntimeError, 'github_hosted_linux_required'):
                Commands(Path(temp), 'emulator-5554').adb('blocked', 'get-state')
            run.assert_not_called()


if __name__ == '__main__':
    unittest.main()
