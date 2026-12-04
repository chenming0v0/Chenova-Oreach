# SPDX-License-Identifier: AGPL-3.0-only
"""GitHub-hosted API34 双 AVD 的业务执行前门禁，CLI 无本机执行开关。"""
import argparse
import json
import os
from pathlib import Path
import re
import sys
import time
import uuid
import xml.etree.ElementTree as ET

from android_device_readiness_diagnostics import LAUNCHER, SETTINGS, diagnose, diagnose_context, focus_package, properties
from android_device_readiness_io import (
    ROOT, Blocked, Budget, CloudRunner, Evidence, identity_from_env, require_hosted,
)


class LauncherBlocked(Exception):
    def __init__(self, snapshot):
        self.snapshot = snapshot


class Readiness:
    def __init__(self, evidence):
        self.e = evidence
        self.budget = evidence.budget
        self.remote_id = uuid.uuid4().hex
        self.seen_faults = None
        self.observed_hierarchy = False

    def boot_id(self):
        value = self.e.adb('boot-id', 'shell', 'cat', '/proc/sys/kernel/random/boot_id').stdout.decode().strip()
        if not re.fullmatch(r'[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}', value):
            raise Blocked('invalid_boot_identity')
        previous = self.e.result['boot_id']
        if previous and previous != value:
            raise Blocked('boot_changed_requires_new_invocation')
        self.e.result['boot_id'] = value

    def wait_boot(self):
        while True:
            state = self.e.adb('get-state', 'get-state', allow_failure=True)
            if state.returncode or state.stdout.strip() != b'device':
                error = state.stderr.decode(errors='replace').strip()
                absent = re.fullmatch(r"(?:adb: )?error: device '(emulator-\d+)' not found", error)
                if not (state.stdout.strip() == b'offline' or error in {'error: device offline', 'adb: error: device offline'}
                        or (absent and absent[1] == self.e.result['serial'])):
                    raise Blocked('device_transport_failed')
                self.budget.pause()
                continue
            serial = self.e.adb('serial', 'get-serialno').stdout.decode().strip()
            if serial != self.e.result['serial']:
                raise Blocked('serial_mismatch')
            props = properties(self.e.adb('boot-properties', 'shell', 'getprop').stdout.decode())
            self.boot_id()
            self.e.result['boot_properties'] = props
            if props.get('sys.boot_completed') == '1' and props.get('init.svc.bootanim', '') in {'', 'stopped'}:
                if (props.get('ro.build.version.sdk') != '34' or props.get('ro.product.cpu.abi') != 'x86_64'
                        or props.get('ro.kernel.qemu', props.get('ro.boot.qemu')) != '1'):
                    raise Blocked('unsupported_device_image')
                return
            self.budget.pause()

    def context(self):
        window = self.e.adb('window', 'shell', 'dumpsys', 'window').stdout.decode(errors='replace')
        processes = self.e.adb('processes', 'shell', 'ps', '-A', '-o', 'PID,NAME').stdout.decode(errors='replace')
        logcat = self.e.adb('logcat', 'logcat', '-b', 'main', '-b', 'system', '-b', 'crash', '-b', 'events',
                          '-d', '-v', 'threadtime', 'ActivityManager:E', 'AndroidRuntime:E', 'libc:F',
                          'am_anr:I', 'am_crash:I', '*:S').stdout.decode(errors='replace')
        return window, processes, logcat

    def snapshot(self, stage):
        entry = {'index': len(self.e.result['snapshots']) + 1, 'stage': stage,
                 'command_start': len(self.e.commands) + 1}
        self.e.result['snapshots'].append(entry)
        self.boot_id()
        props = properties(self.e.adb('properties', 'shell', 'getprop').stdout.decode())
        entry['boot_completed'] = props.get('sys.boot_completed')
        if entry['boot_completed'] != '1':
            raise Blocked('device_no_longer_booted')
        before = self.context()
        png = self.e.adb('screenshot', 'exec-out', 'screencap', '-p', suffix='png').stdout
        if not png.startswith(b'\x89PNG\r\n\x1a\n'):
            raise Blocked('invalid_screenshot')
        remote = f'/data/local/tmp/oreach-readiness-{self.remote_id}-{entry["index"]}.xml'
        dumped = self.e.adb('ui-dump', 'shell', 'uiautomator', 'dump', '--compressed', remote, allow_failure=True)
        read = self.e.adb('ui', 'exec-out', 'cat', remote, suffix='xml', allow_failure=True)
        # 保留前后证据，不能让采样期间消失的故障或授权窗口被重试掩盖。
        window, processes, logcat = self.context()
        entry['command_end'] = len(self.e.commands)
        logcat = before[2] + '\n' + logcat if before[2] != logcat else logcat
        current = entry['context_after'] = diagnose_context(window, processes, logcat)
        prior = entry['context_before'] = diagnose_context(before[0], before[1], logcat)
        for context in (current, prior):
            if context['kind'] == 'blocked':
                entry['diagnosis'] = context
                return entry
        if (prior['focus'].startswith('Application Not Responding:')
                and prior['focus'] != current['focus']):
            # 弹窗在采样期间消失后已无法用当前 XML 核实，不能当作无故障重试。
            entry['diagnosis'] = dict(prior, kind='blocked', reason='unverified_dialog')
            return entry
        missing = f'cat: {remote}: No such file or directory'.encode()
        absent = ((read.stdout.strip(), read.stderr.strip()) in {(missing, b''), (b'', missing)}
                  and read.returncode in {0, 1})
        null_root = (dumped.stderr.strip() == b'ERROR: null root node returned by UiTestAutomationBridge.'
                     and not dumped.stdout.strip() and dumped.returncode in {0, 1})
        xml = read.stdout
        if null_root:
            if read.stderr.strip() and not absent:
                raise Blocked('tool_failed:ui')
            # 明确失败的 dump 即使读到合法旧 XML 也不能使用；其他坏 XML 仍抛解析错误。
            if xml.strip() and not absent:
                root = ET.fromstring(xml)
                if root.tag != 'hierarchy' or not list(root.iter('node')):
                    raise ValueError('UI hierarchy is empty or invalid')
            entry['ui_unavailable'] = 'null_root'
            xml = None
        elif (not dumped.returncode and absent and not dumped.stderr.strip()
              and dumped.stdout.strip() in {b'', b'UI hierchary dumped to: ' + remote.encode(),
                                           b'UI hierarchy dumped to: ' + remote.encode()}):
            entry['ui_unavailable'] = 'current_xml_missing'
            xml = None
        if dumped.returncode and not null_root:
            raise Blocked('tool_failed:ui-dump')
        if read.returncode and not absent:
            raise Blocked('tool_failed:ui')
        entry['diagnosis'] = diagnose(xml, window, processes, logcat)
        return entry

    def checked(self, stage):
        while True:
            entry = self.snapshot(stage)
            diagnosis = entry['diagnosis']
            if diagnosis['kind'] != 'unavailable':
                self.observed_hierarchy = True
                break
            if self.e.result['phase'] != 'boot' or stage != 'preflight' or self.observed_hierarchy:
                raise Blocked('ui_hierarchy_unavailable')
            entry['resample'] = 'cold_boot_within_original_deadline'
            self.budget.pause()
        if diagnosis['kind'] == 'blocked':
            raise Blocked(diagnosis['reason'])
        if diagnosis['kind'] == 'launcher_anr':
            raise LauncherBlocked(entry)
        signatures = {fault['signature'] for fault in diagnosis['faults']}
        if self.seen_faults is not None and signatures - self.seen_faults:
            raise Blocked('new_launcher_anr_without_verified_dialog')
        self.seen_faults = signatures
        return diagnosis

    def expect(self, stage, package):
        while True:
            diagnosis = self.checked(stage)
            if focus_package(diagnosis['focus']) == package and package in diagnosis['interactive_packages']:
                return
            self.budget.pause()

    def start(self, package, action, *extra):
        reply = self.e.adb('start-' + package, 'shell', 'am', 'start', '-W', '--user', '0',
                           '-a', action, *extra, '-p', package)
        output = reply.stdout.decode(errors='replace') + reply.stderr.decode(errors='replace')
        if not re.search(r'^Status:\s*ok\s*$', output, re.MULTILINE) or re.search(r'^(Error|Exception)', output, re.MULTILINE):
            raise Blocked('activity_start_failed:' + package)

    def recover(self, entry):
        if self.e.result['recoveries']:
            raise Blocked('launcher_recovery_exhausted')
        # 操作前再采一次完整证据。只 force-stop 已核实的固定包，不点击弹窗坐标。
        confirm = self.snapshot('confirm-launcher-recovery')
        diagnosis = confirm['diagnosis']
        if diagnosis['kind'] == 'blocked':
            raise Blocked(diagnosis['reason'])
        if diagnosis['kind'] != 'launcher_anr' or diagnosis['pid'] != entry['diagnosis']['pid']:
            raise Blocked('launcher_identity_changed_before_recovery')
        recovery = {'before_snapshot': confirm['index'], 'package': LAUNCHER, 'pid': diagnosis['pid'],
                    'action': 'force-stop-exact-launcher-once', 'status': 'started'}
        self.e.result['recoveries'].append(recovery)
        self.seen_faults = {fault['signature'] for fault in diagnosis['faults']}
        try:
            self.e.adb('recover-launcher', 'shell', 'am', 'force-stop', '--user', '0', LAUNCHER)
            self.start(LAUNCHER, 'android.intent.action.MAIN', '-c', 'android.intent.category.HOME')
            self.expect('after-launcher-recovery', LAUNCHER)
            recovery['status'] = 'rechecked'
        finally:
            if recovery['status'] != 'rechecked':
                recovery['status'] = 'blocked'
                if len(self.e.result['snapshots']) == confirm['index']:
                    # 恢复命令本身失败时也尝试后置采证，不添加预算、不替换原失败。
                    try:
                        self.snapshot('after-launcher-recovery-failure')
                    except (Blocked, ET.ParseError, UnicodeError, ValueError) as exc:
                        recovery['collection_error'] = str(exc)
            recovery['after_snapshot'] = (len(self.e.result['snapshots'])
                if len(self.e.result['snapshots']) > confirm['index'] else None)

    def run(self):
        self.wait_boot()
        while True:
            try:
                # 每轮完整交互前都先看当前故障，不能用 HOME 将未知弹窗藏到后台。
                if not self.checked('preflight')['focus']:
                    self.budget.pause()
                    continue
                self.start(LAUNCHER, 'android.intent.action.MAIN', '-c', 'android.intent.category.HOME')
                self.expect('home', LAUNCHER)
                self.start(SETTINGS, 'android.settings.SETTINGS')
                self.expect('settings', SETTINGS)
                self.e.adb('home-input', 'shell', 'input', 'keyevent', 'KEYCODE_HOME')
                self.expect('home-after-input', LAUNCHER)
                self.budget.pause()
                self.expect('stable-home', LAUNCHER)
                self.budget.remaining()
                return
            except LauncherBlocked as exc:
                try:
                    self.recover(exc.snapshot)
                except LauncherBlocked as repeated:
                    raise Blocked('launcher_recovery_exhausted') from repeated


def check_device(identity, output, timeout=180, *, runner=None, clock=time.monotonic, sleep=time.sleep):
    if runner is None or isinstance(runner, CloudRunner):
        require_hosted()
        runner = runner or CloudRunner()
    budget = Budget(timeout, clock, sleep)
    evidence = Evidence(output, identity, runner, budget)
    try:
        source = evidence.command('source', ['git', '-C', str(ROOT), 'rev-parse', 'HEAD']).stdout.decode().strip()
        if source != identity['source_sha']:
            raise Blocked('source_sha_mismatch')
        files = [str(path.relative_to(ROOT)).replace('\\', '/')
                 for path in sorted(Path(__file__).parent.glob('android_device_readiness*.py'))]
        evidence.command('tracked-helpers', ['git', '-C', str(ROOT), 'ls-files', '--error-unmatch', '--', *files])
        evidence.command('clean-helpers', ['git', '-C', str(ROOT), 'diff', '--exit-code', 'HEAD', '--', *files])
        Readiness(evidence).run()
    except Blocked as exc:
        return evidence.finish(exc.reason)
    except (ET.ParseError, UnicodeError, ValueError) as exc:
        return evidence.finish('invalid_diagnostic:' + type(exc).__name__)
    return evidence.finish()


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--phase', choices=('boot', 'pre-case'), required=True)
    parser.add_argument('--label', required=True, help='AVD role or case/audio/role identity')
    parser.add_argument('--output', type=Path, required=True, help='New evidence directory for this invocation')
    parser.add_argument('--timeout', type=float, default=180, help='Single total budget, at most 360 seconds')
    args = parser.parse_args(argv)
    try:
        require_hosted()
        identity = identity_from_env(os.environ, args.serial, args.phase, args.label)
        result = check_device(identity, args.output, args.timeout)
    except (Blocked, OSError, ValueError) as exc:
        print(f'Android readiness blocked: {exc}', file=sys.stderr)
        return 2
    print(json.dumps({key: result[key] for key in ('status', 'reason', 'source_sha', 'run_id', 'run_attempt', 'serial')}))
    return 0 if result['status'] == 'ready' else 1


if __name__ == '__main__':
    raise SystemExit(main())
