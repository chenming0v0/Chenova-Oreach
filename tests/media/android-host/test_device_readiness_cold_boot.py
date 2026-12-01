# SPDX-License-Identifier: AGPL-3.0-only
"""冷启动采样的纯 Python 回归，所有设备响应均注入。"""
import argparse
from contextlib import ExitStack
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

import test_device_readiness as fixtures

WORK = None
NULL_ROOT = b'ERROR: null root node returned by UiTestAutomationBridge.\n'


class ColdBootTests(unittest.TestCase):
    def setUp(self):
        self.clock = fixtures.Clock()
        self.fake = fixtures.FakeAndroid(self.clock)
        self.output = Path(tempfile.mkdtemp(prefix=self._testMethodName + '-', dir=WORK)) / 'evidence'
        self.identity = fixtures.boundary.identity_from_env(fixtures.ENV, fixtures.SERIAL, 'boot', 'initial-host')
        self.stack = ExitStack()
        self.addCleanup(self.stack.close)
        for name in ('run', 'Popen', 'call', 'check_call', 'check_output'):
            self.stack.enter_context(patch.object(subprocess, name, side_effect=AssertionError('禁止真实进程')))
        self.missing_rounds = 1
        self.round = 0
        self.dump_paths = []
        self.mode = 'null-root'
        self.fake.inject = self.inject

    def inject(self, argv, timeout):
        if 'uiautomator' in argv:
            self.round += 1
            self.dump_paths.append(argv[-1])
            if self.round <= self.missing_rounds and self.mode != 'missing-only':
                return subprocess.CompletedProcess(argv, 0, b'', NULL_ROOT)
        if argv[3:5] == ['exec-out', 'cat'] and self.round <= self.missing_rounds:
            if self.mode == 'stale-xml':
                return subprocess.CompletedProcess(argv, 0, fixtures.surface(fixtures.LAUNCHER), b'')
            if self.mode == 'malformed-xml':
                return subprocess.CompletedProcess(argv, 0, b'<hierarchy><node', b'')
            if self.mode == 'empty':
                return subprocess.CompletedProcess(argv, 0, b'', b'')
            remote = argv[-1] if self.mode != 'wrong-path' else '/data/local/tmp/previous.xml'
            data = f'cat: {remote}: No such file or directory\n'.encode()
            if self.mode == 'nonzero-read':
                return subprocess.CompletedProcess(argv, 1, b'', data)
            return subprocess.CompletedProcess(argv, 0, data, b'')

    def run_check(self, timeout=30):
        return fixtures.readiness.check_device(self.identity, self.output, timeout, runner=self.fake,
                                               clock=self.clock.now, sleep=self.clock.sleep)

    def assert_full_gate(self, result):
        self.assertEqual(result['status'], 'ready')
        self.assertEqual([s['stage'] for s in result['snapshots']][-5:],
                         ['preflight', 'home', 'settings', 'home-after-input', 'stable-home'])
        self.assertTrue(any(a[-1] == fixtures.SETTINGS for a in self.fake.actions))
        self.assertIn(['shell', 'input', 'keyevent', 'KEYCODE_HOME'], self.fake.actions)
        self.assertEqual(len(self.dump_paths), len(set(self.dump_paths)))
        first_action = next(i for i, (a, _, _) in enumerate(self.fake.calls) if 'start' in a)
        dumps_before_action = sum('uiautomator' in a for a, _, _ in self.fake.calls[:first_action])
        self.assertEqual(dumps_before_action, self.missing_rounds + 1)

    def test_null_root_missing_then_fresh_snapshot_enters_full_gate(self):
        result = self.run_check()
        self.assert_full_gate(result)
        self.assertEqual(result['snapshots'][0]['ui_unavailable'], 'null_root')
        commands = json.loads((self.output / 'commands.json').read_text())
        for snapshot in result['snapshots'][:2]:
            records = commands[snapshot['command_start'] - 1:snapshot['command_end']]
            for label, count in [('window', 2), ('processes', 2), ('logcat', 2), ('screenshot', 1)]:
                self.assertEqual(sum(f'-{label}.stdout.' in r['stdout'] for r in records), count)
            self.assertEqual(snapshot['boot_completed'], '1')
        self.assertEqual(result['execution'], 'injected-mock')

    def test_missing_current_xml_without_null_root_can_retry(self):
        self.mode = 'missing-only'
        result = self.run_check()
        self.assert_full_gate(result)
        self.assertEqual(result['snapshots'][0]['ui_unavailable'], 'current_xml_missing')

    def test_null_root_discards_parseable_stale_xml(self):
        self.mode = 'stale-xml'
        self.assert_full_gate(self.run_check())

    def test_null_root_and_empty_output_can_retry(self):
        self.mode = 'empty'
        self.assert_full_gate(self.run_check())

    def test_nonzero_exact_missing_file_can_retry(self):
        self.mode = 'nonzero-read'
        self.assert_full_gate(self.run_check())

    def test_persistent_null_root_exhausts_original_budget_without_input(self):
        self.missing_rounds = 10000
        result = self.run_check(timeout=12)
        self.assertEqual((result['status'], result['reason']), ('blocked', 'total_budget_exhausted'))
        self.assertGreater(self.round, 1)
        self.assertFalse(self.fake.actions)
        self.assertLessEqual(self.clock.now(), 12.00001)
        self.assertTrue(all(timeout <= 12 - start + 0.00001 for _, timeout, start in self.fake.calls))

    def test_arbitrary_parse_error_with_null_root_still_blocks(self):
        self.mode = 'malformed-xml'
        self.assertEqual(self.run_check()['reason'], 'invalid_diagnostic:ParseError')
        self.assertEqual(self.round, 1)

    def test_different_missing_path_is_not_a_current_snapshot(self):
        self.mode = 'wrong-path'
        self.assertEqual(self.run_check()['reason'], 'invalid_diagnostic:ParseError')

    def test_pre_case_cannot_use_cold_boot_retry(self):
        self.identity['phase'] = 'pre-case'
        self.assertEqual(self.run_check()['reason'], 'ui_hierarchy_unavailable')
        self.assertEqual(self.round, 1)
        self.assertFalse(self.fake.actions)

    def test_missing_xml_after_first_good_hierarchy_is_not_retried(self):
        def inject(argv, timeout):
            if 'uiautomator' in argv:
                self.missing_rounds = 0 if self.round == 0 else 100
            return self.inject(argv, timeout)
        self.fake.inject = inject
        result = self.run_check()
        self.assertEqual(result['reason'], 'ui_hierarchy_unavailable')
        self.assertEqual(self.round, 2)

    def test_product_anr_precedes_missing_xml_and_system_fault(self):
        self.fake.logs = fixtures.anr('com.google.android.gms.persistent') + fixtures.anr(fixtures.PRODUCT)
        result = self.run_check()
        self.assertEqual(result['reason'], 'product_failure')
        self.assertFalse(self.fake.actions)
        self.assertEqual(self.round, 1)

    def test_system_anr_precedes_missing_xml(self):
        self.fake.logs = fixtures.anr('com.google.android.gms.persistent')
        self.assertEqual(self.run_check()['reason'], 'system_failure_requires_fresh_boot')
        self.assertFalse(self.fake.actions)

    def test_crash_precedes_missing_xml(self):
        self.fake.logs = ('12-01 21:29:00.000 333 333 E AndroidRuntime: FATAL EXCEPTION: main\n'
                          f'12-01 21:29:00.000 333 333 E AndroidRuntime: Process: {fixtures.PRODUCT}, PID: 333\n')
        self.assertEqual(self.run_check()['reason'], 'product_failure')
        self.assertFalse(self.fake.actions)

    def test_permission_window_precedes_missing_xml(self):
        self.fake.view = 'com.google.android.permissioncontroller'
        self.assertEqual(self.run_check()['reason'], 'unhandled_foreground_window')
        self.assertFalse(self.fake.actions)

    def test_disappearing_permission_window_is_preserved(self):
        self.fake.view = 'com.android.systemui'
        def inject(argv, timeout):
            if 'uiautomator' in argv:
                self.fake.view = fixtures.LAUNCHER
            return self.inject(argv, timeout)
        self.fake.inject = inject
        result = self.run_check()
        self.assertEqual(result['reason'], 'unhandled_foreground_window')
        self.assertFalse(self.fake.actions)

    def assert_disappearing_launcher_dialog_blocks(self, missing_rounds):
        self.missing_rounds = missing_rounds
        self.fake.blocked, self.fake.logs = True, fixtures.anr()
        def inject(argv, timeout):
            if 'uiautomator' in argv:
                self.fake.blocked = False
            return self.inject(argv, timeout)
        self.fake.inject = inject
        result = self.run_check()
        self.assertEqual((result['status'], result['reason']), ('blocked', 'unverified_dialog'))
        self.assertEqual(self.round, 1)
        self.assertFalse(self.fake.actions)
        self.assertFalse(result['recoveries'])
        first = result['snapshots'][0]
        self.assertNotIn('resample', first)
        self.assertEqual(first['context_before']['focus'], f'Application Not Responding: {fixtures.LAUNCHER}')
        self.assertFalse(first['context_after']['focus'].startswith('Application Not Responding:'))

    def test_disappearing_launcher_dialog_with_missing_xml_is_not_retried(self):
        self.assert_disappearing_launcher_dialog_blocks(1)

    def test_disappearing_launcher_dialog_with_fresh_xml_is_not_backgrounded(self):
        self.assert_disappearing_launcher_dialog_blocks(0)

    def test_launcher_dialog_without_xml_does_not_authorize_retry_or_recovery(self):
        self.fake.blocked, self.fake.logs = True, fixtures.anr()
        result = self.run_check()
        self.assertEqual(result['reason'], 'unverified_dialog')
        self.assertFalse(self.fake.actions)
        self.assertFalse(result['recoveries'])


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--work', required=True, type=Path)
    args, rest = parser.parse_known_args()
    WORK = args.work
    WORK.mkdir(parents=True, exist_ok=False)
    unittest.main(argv=[sys.argv[0], *rest])
