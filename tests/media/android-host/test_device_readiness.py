# SPDX-License-Identifier: AGPL-3.0-only
"""纯 Python 文件与注入 mock 回归；不调用 ADB、模拟器、应用或编译器。"""
import argparse
from contextlib import redirect_stderr
import hashlib
import io
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / 'scripts' / 'media'))
import android_device_readiness as readiness
import android_device_readiness_diagnostics as diagnostics
import android_device_readiness_io as boundary

ENV = {'GITHUB_ACTIONS': 'true', 'RUNNER_ENVIRONMENT': 'github-hosted', 'RUNNER_OS': 'Linux',
       'GITHUB_SERVER_URL': 'https://github.com', 'GITHUB_REPOSITORY': 'chenming0v0/Chenova-Oreach',
       'GITHUB_SHA': '1' * 40, 'GITHUB_RUN_ID': '46718540953', 'GITHUB_RUN_ATTEMPT': '1'}
SERIAL = 'emulator-5554'
BOOT_ID = 'c0a1782a-c409-4259-87b0-223092620f27'
LAUNCHER = diagnostics.LAUNCHER
SETTINGS = diagnostics.SETTINGS
PRODUCT = diagnostics.PRODUCT + '.android'
WORK = None


def anr(process=LAUNCHER, pid='1087', stamp='19:28:19.080'):
    prefix = f'12-01 {stamp}   522  2446 E ActivityManager: '
    return (prefix + f'ANR in {process}\n' + prefix + f'PID: {pid}\n' +
            prefix + 'Reason: Input dispatching timed out (Application does not have a focused window)\n')


def dialog(title=diagnostics.LAUNCHER_DIALOG, owner='android'):
    return (f'<hierarchy><node package="{owner}" resource-id="android:id/alertTitle" text="{title}"/>'
            f'<node package="{owner}" resource-id="android:id/aerr_close" enabled="true" clickable="true"/>'
            f'<node package="{owner}" resource-id="android:id/aerr_wait" enabled="true" clickable="true"/></hierarchy>').encode()


def surface(package):
    return f'<hierarchy><node package="{package}" enabled="true" clickable="true"/></hierarchy>'.encode()


class Clock:
    def __init__(self):
        self.value = 0.0
        self.sleeps = []

    def now(self):
        return self.value

    def sleep(self, seconds):
        self.sleeps.append(seconds)
        self.value += seconds


class FakeAndroid:
    """按系统状态响应真实 argv，验证输入确实改变了观测页面。"""
    def __init__(self, clock, *, blocked=False):
        self.clock = clock
        self.calls, self.actions = [], []
        self.view, self.pid = LAUNCHER, '1087'
        self.blocked = blocked
        self.logs = anr() if blocked else ''
        self.title = diagnostics.LAUNCHER_DIALOG
        self.dialog_owner = 'android'
        self.window_override = None
        self.boot = True
        self.boot_id = BOOT_ID
        self.source = ENV['GITHUB_SHA']
        self.actual_serial = SERIAL
        self.api = '34'
        self.recover_stuck = False
        self.after_recovery_logs = None
        self.after_home_logs = None
        self.bad_xml = False
        self.bad_png = False
        self.settings_stuck = False
        self.inject = None
        self.force_stops = 0
        self.offline_count = 0

    def run(self, argv, timeout):
        self.calls.append((argv, timeout, self.clock.now()))
        assert 0 < timeout <= 15
        self.clock.value += min(0.02, timeout)
        if self.inject:
            override = self.inject(argv, timeout)
            if override is not None:
                return override
        if argv[0] == 'git':
            data = self.source.encode() if 'rev-parse' in argv else b''
            return subprocess.CompletedProcess(argv, 0, data, b'')
        assert argv[:3] == ['adb', '-s', SERIAL], argv
        command = argv[3:]
        data = b''
        if command == ['get-state']:
            if self.offline_count:
                self.offline_count -= 1
                return subprocess.CompletedProcess(argv, 1, b'', b'error: device offline')
            data = b'device\n'
        elif command == ['get-serialno']:
            data = self.actual_serial.encode()
        elif command == ['shell', 'getprop']:
            data = (f'[sys.boot_completed]: [{1 if self.boot else 0}]\n[init.svc.bootanim]: [stopped]\n'
                    f'[ro.build.version.sdk]: [{self.api}]\n[ro.product.cpu.abi]: [x86_64]\n'
                    '[ro.kernel.qemu]: [1]\n[ro.build.fingerprint]: [mock-google-api34]\n').encode()
        elif command == ['shell', 'cat', '/proc/sys/kernel/random/boot_id']:
            data = self.boot_id.encode()
        elif command == ['shell', 'dumpsys', 'window']:
            focus = f'Application Not Responding: {LAUNCHER}' if self.blocked else self.view + '/.MainActivity'
            data = (self.window_override if self.window_override is not None else f'mCurrentFocus=Window{{abcd u0 {focus}}}\n').encode()
        elif command == ['shell', 'ps', '-A', '-o', 'PID,NAME']:
            data = f'PID NAME\n{self.pid} {LAUNCHER}\n522 system_server\n'.encode()
        elif command[0] == 'logcat':
            assert '-c' not in command
            data = self.logs.encode()
        elif command == ['exec-out', 'screencap', '-p']:
            data = b'invalid' if self.bad_png else b'\x89PNG\r\n\x1a\nmock-only'
        elif command[:4] == ['shell', 'uiautomator', 'dump', '--compressed']:
            data = b'UI hierchary dumped to: ' + command[4].encode()
        elif command[:2] == ['exec-out', 'cat']:
            data = b'invalid' if self.bad_xml else dialog(self.title, self.dialog_owner) if self.blocked else surface(self.view)
        elif command[:3] == ['shell', 'am', 'force-stop']:
            assert command == ['shell', 'am', 'force-stop', '--user', '0', LAUNCHER]
            self.actions.append(command)
            self.force_stops += 1
            self.blocked = self.recover_stuck
            self.pid = '2001'
            if self.recover_stuck:
                self.logs += anr(pid=self.pid, stamp='19:29:00.000')
            if self.after_recovery_logs:
                self.logs += self.after_recovery_logs
        elif command[:3] == ['shell', 'am', 'start']:
            self.actions.append(command)
            if not self.blocked and not (self.settings_stuck and command[-1] == SETTINGS):
                self.view = command[-1]
            data = b'Status: ok\nActivity: fixture\nComplete\n'
        elif command == ['shell', 'input', 'keyevent', 'KEYCODE_HOME']:
            self.actions.append(command)
            self.view = LAUNCHER
            if self.after_home_logs:
                self.logs += self.after_home_logs
        else:
            raise AssertionError(argv)
        return subprocess.CompletedProcess(argv, 0, data, b'')


class ReadinessTests(unittest.TestCase):
    def setUp(self):
        self.clock = Clock()
        self.fake = FakeAndroid(self.clock)
        self.output = Path(tempfile.mkdtemp(prefix=self._testMethodName + '-', dir=WORK)) / 'evidence'
        self.identity = boundary.identity_from_env(ENV, SERIAL, 'pre-case', 'consentStopAndRotation/audio-false/host')
        self.real_run = patch.object(subprocess, 'run', side_effect=AssertionError('No real subprocess is allowed'))
        self.real_run.start()
        self.addCleanup(self.real_run.stop)

    def run_check(self, timeout=90):
        return readiness.check_device(self.identity, self.output, timeout, runner=self.fake,
                                      clock=self.clock.now, sleep=self.clock.sleep)

    def assert_blocked(self, reason):
        result = self.run_check()
        self.assertEqual((result['status'], result['reason']), ('blocked', reason))
        self.assertFalse(self.fake.actions)
        return result

    def test_healthy_requires_settings_and_home_input(self):
        result = self.run_check()
        self.assertEqual(result['status'], 'ready')
        self.assertEqual([s['stage'] for s in result['snapshots']],
                         ['preflight', 'home', 'settings', 'home-after-input', 'stable-home'])
        self.assertEqual(self.fake.force_stops, 0)
        self.assertEqual(self.fake.view, LAUNCHER)
        self.assertTrue(any(a[-1] == SETTINGS for a in self.fake.actions))
        self.assertIn(['shell', 'input', 'keyevent', 'KEYCODE_HOME'], self.fake.actions)

    def test_verified_launcher_recovers_once_and_retains_both_sides(self):
        self.fake.blocked, self.fake.logs = True, anr()
        result = self.run_check()
        self.assertEqual(result['status'], 'ready')
        self.assertEqual(self.fake.force_stops, 1)
        recovery = result['recoveries'][0]
        self.assertEqual(recovery['status'], 'rechecked')
        self.assertLess(recovery['before_snapshot'], recovery['after_snapshot'])
        self.assertEqual(result['snapshots'][recovery['before_snapshot'] - 1]['diagnosis']['pid'], '1087')
        self.assertTrue(list(self.output.glob('*.xml')))
        self.assertTrue(list(self.output.glob('*.png')))
        self.assertIn('stable-home', [s['stage'] for s in result['snapshots']])

    def test_real_combined_launcher_and_gms_anr_requires_fresh_boot(self):
        self.fake.blocked, self.fake.logs = True, anr() + anr('com.google.android.gms.persistent', '1424')
        self.assert_blocked('system_failure_requires_fresh_boot')

    def test_product_anr_has_priority_over_system_and_launcher(self):
        self.fake.blocked = True
        self.fake.logs = anr() + anr('com.google.android.gms.persistent', '1424') + anr(PRODUCT, '333')
        self.assert_blocked('product_failure')

    def test_product_java_crash_cannot_be_hidden(self):
        self.fake.logs = ('12-01 19:28:19.080 333 333 E AndroidRuntime: FATAL EXCEPTION: main\n'
                          f'12-01 19:28:19.080 333 333 E AndroidRuntime: Process: {PRODUCT}, PID: 333\n')
        self.assert_blocked('product_failure')

    def test_unknown_anr_is_not_recovered(self):
        self.fake.logs = anr('org.example.unknown', '333')
        self.assert_blocked('unhandled_process_failure')

    def test_unknown_native_crash_is_not_recovered(self):
        self.fake.logs = '12-01 19:28:19.080 333 333 F libc    : Fatal signal 11 (SIGSEGV)\n'
        self.assert_blocked('unhandled_process_failure')

    def test_title_alone_does_not_authorize_recovery(self):
        self.fake.blocked = True
        self.assert_blocked('unverified_dialog')

    def test_pid_must_match_current_process(self):
        self.fake.blocked, self.fake.logs = True, anr(pid='9999')
        self.assert_blocked('unverified_dialog')

    def test_window_identity_must_match_launcher(self):
        self.fake.blocked, self.fake.logs = True, anr()
        self.fake.window_override = f'mCurrentFocus=Window{{abcd u0 Application Not Responding: {PRODUCT}}}'
        self.assert_blocked('unverified_dialog')

    def test_system_dialog_owner_must_be_android(self):
        self.fake.blocked, self.fake.logs = True, anr()
        self.fake.dialog_owner = PRODUCT
        self.assert_blocked('unverified_dialog')

    def test_permission_dialog_is_not_backgrounded(self):
        self.fake.view = 'com.google.android.permissioncontroller'
        self.assert_blocked('unhandled_foreground_window')

    def test_projection_consent_is_not_backgrounded(self):
        self.fake.view = 'com.android.systemui'
        self.assert_blocked('unhandled_foreground_window')

    def test_unknown_error_dialog_is_not_closed(self):
        self.fake.blocked, self.fake.title = True, 'Something failed'
        self.assert_blocked('unverified_dialog')

    def test_recovery_exhaustion_stays_failed(self):
        self.fake.blocked, self.fake.logs, self.fake.recover_stuck = True, anr(), True
        result = self.run_check()
        self.assertEqual(result['reason'], 'launcher_recovery_exhausted')
        self.assertEqual(self.fake.force_stops, 1)
        self.assertEqual(result['status'], 'blocked')
        self.assertEqual(result['snapshots'][-1]['stage'], 'after-launcher-recovery')

    def test_recovery_command_failure_keeps_after_evidence_and_original_failure(self):
        self.fake.blocked, self.fake.logs = True, anr()
        self.fake.inject = lambda argv, timeout: subprocess.CompletedProcess(argv, 1, b'', b'failed') if 'force-stop' in argv else None
        result = self.run_check()
        self.assertEqual(result['reason'], 'tool_failed:recover-launcher')
        self.assertEqual(result['recoveries'][0]['status'], 'blocked')
        self.assertEqual(result['snapshots'][-1]['stage'], 'after-launcher-recovery-failure')
        self.assertGreater(result['recoveries'][0]['after_snapshot'], result['recoveries'][0]['before_snapshot'])

    def test_recovery_budget_does_not_restart(self):
        self.fake.blocked, self.fake.logs = True, anr()
        result = self.run_check(timeout=1)
        self.assertEqual(result['status'], 'blocked')
        self.assertEqual(result['reason'], 'total_budget_exhausted')
        self.assertEqual(self.fake.force_stops, 1)
        self.assertLessEqual(self.clock.now(), 1.00001)
        self.assertTrue(all(timeout <= 1 - start + 0.00001 for _, timeout, start in self.fake.calls))

    def test_changed_pid_before_recovery_prevents_force_stop(self):
        def change(argv, timeout):
            if 'uiautomator' in argv and len([c for c, _, _ in self.fake.calls if 'uiautomator' in c]) == 2:
                self.fake.pid = '2001'
                self.fake.logs += anr(pid='2001', stamp='19:29:00.000')
        self.fake.blocked, self.fake.logs = True, anr()
        self.fake.inject = change
        self.assert_blocked('launcher_identity_changed_before_recovery')

    def test_success_exit_with_activity_error_still_blocks(self):
        self.fake.inject = lambda argv, timeout: subprocess.CompletedProcess(argv, 0, b'Error: Activity not started', b'') if 'start' in argv else None
        result = self.run_check()
        self.assertEqual(result['reason'], 'activity_start_failed:' + LAUNCHER)
        self.assertEqual(result['status'], 'blocked')

    def test_unauthorized_transport_is_not_retried_as_boot(self):
        self.fake.inject = lambda argv, timeout: subprocess.CompletedProcess(argv, 1, b'', b'error: device unauthorized') if 'get-state' in argv else None
        self.assert_blocked('device_transport_failed')
        self.assertFalse(self.clock.sleeps)

    def test_unsupported_image_is_rejected(self):
        self.fake.api = '35'
        self.assert_blocked('unsupported_device_image')

    def test_product_crash_after_recovery_still_blocks(self):
        self.fake.blocked, self.fake.logs = True, anr()
        self.fake.after_recovery_logs = anr(PRODUCT, '333')
        result = self.run_check()
        self.assertEqual(result['reason'], 'product_failure')
        self.assertEqual(self.fake.force_stops, 1)

    def test_new_launcher_anr_during_stability_cannot_pass(self):
        self.fake.after_home_logs = anr(stamp='19:31:00.000')
        result = self.run_check()
        self.assertEqual(result['reason'], 'new_launcher_anr_without_verified_dialog')

    def test_old_launcher_log_without_dialog_requires_full_health_checks(self):
        self.fake.logs = anr()
        result = self.run_check()
        self.assertEqual(result['status'], 'ready')
        self.assertEqual(len(result['snapshots']), 5)
        self.assertFalse(result['recoveries'])

    def test_missing_focus_output_is_a_diagnostic_failure(self):
        self.fake.window_override = 'dumpsys service unavailable'
        self.assert_blocked('invalid_diagnostic:ValueError')

    def test_null_focus_waits_without_sending_input(self):
        self.fake.window_override = 'mCurrentFocus=null'
        result = self.run_check(timeout=5)
        self.assertEqual(result['reason'], 'total_budget_exhausted')
        self.assertFalse(self.fake.actions)
        self.assertLessEqual(self.clock.now(), 5.00001)

    def test_settings_that_never_receives_focus_exhausts_total_budget(self):
        self.fake.settings_stuck = True
        result = self.run_check(timeout=6)
        self.assertEqual(result['reason'], 'total_budget_exhausted')
        self.assertLessEqual(self.clock.now(), 6.00001)
        self.assertEqual(self.fake.force_stops, 0)
        self.assertTrue(all(timeout <= 6 - start + 0.00001 for _, timeout, start in self.fake.calls))

    def test_boot_polling_uses_same_total_budget(self):
        self.fake.boot = False
        result = self.run_check(timeout=5)
        self.assertEqual(result['reason'], 'total_budget_exhausted')
        self.assertEqual(result['boot_id'], BOOT_ID)
        self.assertFalse(self.fake.actions)
        self.assertLessEqual(self.clock.now(), 5.00001)

    def test_initial_offline_can_become_ready(self):
        self.fake.offline_count = 2
        self.assertEqual(self.run_check()['status'], 'ready')

    def test_tool_nonzero_preserves_raw_evidence_and_fails(self):
        self.fake.inject = lambda argv, timeout: subprocess.CompletedProcess(argv, 1, b'partial', b'disconnected') if 'uiautomator' in argv else None
        result = self.assert_blocked('tool_failed:ui-dump')
        self.assertTrue(list(self.output.glob('*window.stdout.txt')))
        self.assertTrue(list(self.output.glob('*logcat.stdout.txt')))
        self.assertTrue(list(self.output.glob('*.png')))
        self.assertEqual(result['snapshots'][0]['stage'], 'preflight')

    def test_tool_timeout_is_bounded_and_retains_output(self):
        def timeout(argv, seconds):
            if 'uiautomator' in argv:
                self.clock.value += seconds - 0.02
                raise subprocess.TimeoutExpired(argv, seconds, output=b'partial ui', stderr=b'busy')
        self.fake.inject = timeout
        result = self.run_check(timeout=5)
        self.assertEqual(result['reason'], 'tool_timeout')
        self.assertLessEqual(self.clock.now(), 5.00001)
        self.assertIn(b'partial ui', [p.read_bytes() for p in self.output.glob('*.txt')])
        self.assertFalse(self.fake.actions)

    def test_missing_tool_never_becomes_ready(self):
        def missing(argv, timeout):
            if argv[0] == 'adb':
                raise FileNotFoundError('adb not found')
        self.fake.inject = missing
        self.assert_blocked('tool_unavailable')

    def test_invalid_xml_is_not_silent_success(self):
        self.fake.bad_xml = True
        self.assert_blocked('invalid_diagnostic:ParseError')

    def test_invalid_screenshot_is_not_silent_success(self):
        self.fake.bad_png = True
        self.assert_blocked('invalid_screenshot')

    def test_source_mismatch_prevents_any_adb(self):
        self.fake.source = '2' * 40
        self.assert_blocked('source_sha_mismatch')
        self.assertTrue(all(argv[0] == 'git' for argv, _, _ in self.fake.calls))

    def test_serial_mismatch_prevents_ui_commands(self):
        self.fake.actual_serial = 'emulator-5556'
        self.assert_blocked('serial_mismatch')

    def test_boot_change_during_probe_cannot_pass(self):
        def change(argv, timeout):
            if 'screencap' in argv:
                self.fake.boot_id = 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa'
        self.fake.inject = change
        result = self.run_check()
        self.assertEqual(result['reason'], 'boot_changed_requires_new_invocation')

    def test_evidence_binds_identity_commands_and_all_file_hashes(self):
        result = self.run_check()
        saved = json.loads((self.output / 'result.json').read_text(encoding='utf-8'))
        self.assertEqual(result, saved)
        for key, value in self.identity.items():
            self.assertEqual(saved[key], value)
        self.assertEqual(saved['execution'], 'injected-mock')
        self.assertEqual(saved['boot_id'], BOOT_ID)
        for item in saved['files']:
            self.assertEqual(hashlib.sha256((self.output / item['path']).read_bytes()).hexdigest(), item['sha256'])
        sums = (self.output / 'SHA256SUMS').read_text(encoding='utf-8').splitlines()
        self.assertEqual(len(sums), len(list(self.output.iterdir())) - 1)
        for line in sums:
            digest, name = line.split('  ', 1)
            self.assertEqual(digest, hashlib.sha256((self.output / name).read_bytes()).hexdigest())
        commands = json.loads((self.output / 'commands.json').read_text(encoding='utf-8'))
        self.assertTrue(all(item['argv'][1:3] == ['-s', SERIAL] for item in commands if item['argv'][0] == 'adb'))

    def test_existing_evidence_directory_is_not_overwritten(self):
        self.output.mkdir()
        (self.output / 'keep.txt').write_text('original', encoding='utf-8')
        with self.assertRaises(FileExistsError):
            self.run_check()
        self.assertFalse(self.fake.calls)
        self.assertEqual((self.output / 'keep.txt').read_text(), 'original')

    def test_event_buffer_anr_and_crash_are_parsed(self):
        for tag, kind in [('am_anr', 'anr'), ('am_crash', 'crash')]:
            faults = diagnostics.faults_from_log(f'12-01 19:28:19.080 522 623 I {tag}: [0,333,{PRODUCT},123,reason]')
            self.assertEqual((faults[0].process, faults[0].pid, faults[0].kind), (PRODUCT, '333', kind))

    def test_local_and_self_hosted_cli_reject_before_subprocess_or_output(self):
        args = ['--serial', SERIAL, '--phase', 'boot', '--label', 'host', '--output', str(self.output)]
        variants = [({}, 'win32', 'HEI1491'), (ENV, 'win32', 'HEI1491'),
                    ({**ENV, 'RUNNER_ENVIRONMENT': 'self-hosted'}, 'linux', 'cloud'),
                    (ENV, 'linux', 'HEI1491'), ({**ENV, 'COMPUTERNAME': 'hei1491'}, 'linux', 'cloud')]
        for env, platform, host in variants:
            with self.subTest(env=env, platform=platform, host=host), patch.dict(boundary.os.environ, env, clear=True), \
                    patch.object(boundary.sys, 'platform', platform), patch.object(boundary.platform, 'node', return_value=host), \
                    redirect_stderr(io.StringIO()):
                self.assertEqual(readiness.main(args), 2)
                with self.assertRaises(boundary.Blocked):
                    boundary.CloudRunner().run(['adb', '-s', SERIAL, 'get-state'], 1)
                with self.assertRaises(boundary.Blocked):
                    readiness.check_device(self.identity, self.output)
        self.assertFalse(self.output.exists())

    def test_invalid_binding_is_rejected_as_pure_function(self):
        for key, value in [('GITHUB_SHA', '16424e0'), ('GITHUB_RUN_ID', ''), ('GITHUB_RUN_ATTEMPT', '0')]:
            with self.subTest(key=key), self.assertRaises(boundary.Blocked):
                boundary.identity_from_env({**ENV, key: value}, SERIAL, 'boot', 'host')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--work', type=Path, required=True, help='New scratch directory for mock evidence')
    args, remaining = parser.parse_known_args()
    WORK = args.work
    WORK.mkdir(parents=True, exist_ok=False)
    unittest.main(argv=[sys.argv[0], *remaining])
