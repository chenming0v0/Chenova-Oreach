# SPDX-License-Identifier: AGPL-3.0-only
"""复用同次云端构建 APK，在独立 API34 AVD 执行扫码验收并保留失败证据。"""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys

from scan_contract import ROOT, APK_PATHS, PACKAGE, dump, parse_instrumentation, write_junit

sys.path.insert(0, str(ROOT / 'scripts/media'))
from android_device_readiness import check_device
from android_device_readiness_io import Blocked, identity_from_env, require_hosted
from android_device_readiness_diagnostics import faults_from_log

from instrumentation_contract import source_contract

SCAN_CLASSES = tuple(PACKAGE + '.' + name for name in (
    'AndroidScanToolsTest', 'ScanImageDecoderTest', 'AndroidScanCameraTest',
    'ScanToolsUserPathTest', 'AndroidScanCameraEpochTest'))

APP = 'io.github.chenming0v0.oreach.control2.debug'


class Commands:
    def __init__(self, output, serial):
        self.output, self.serial, self.records = output, serial, []

    def adb(self, label, *args, timeout=60):
        require_hosted()
        stdout, stderr = self.output / (label + '.stdout.txt'), self.output / (label + '.stderr.txt')
        record = {'label': label, 'argv': ['adb', '-s', self.serial, *args], 'timeout_seconds': timeout,
                  'stdout': stdout.name, 'stderr': stderr.name, 'returncode': None}
        self.records.append(record)
        try:
            with stdout.open('wb') as out, stderr.open('wb') as err:
                reply = subprocess.run(record['argv'], stdout=out, stderr=err, timeout=timeout, check=False)
            record['returncode'] = reply.returncode
        except (OSError, subprocess.TimeoutExpired) as exc:
            record['error'] = type(exc).__name__
        finally:
            dump(self.output / 'commands.json', self.records)
        return record['returncode']

    def checked(self, label, *args, timeout=60):
        if self.adb(label, *args, timeout=timeout) != 0:
            raise ValueError('device_command_failed:' + label)


def execute(incoming, output, serial):
    require_hosted()
    output.mkdir(parents=True, exist_ok=True)
    problems, result = [], {}
    state = dict(schema_version=1, status='pending', execution='github-hosted', serial=serial,
                 android_api=34, android_abi='x86_64', scan_require_torch=False,
                 torch_hardware='pending_hardware_scanRequireTorch_true',
                 camera_result='not_run', picker_result='not_run')
    dump(output / 'result.json', state)
    commands = Commands(output, serial)
    device_started = False
    try:
        readiness_id = identity_from_env(os.environ, serial, 'pre-case', 'isolated-scan')
        ready = check_device(readiness_id, output / 'device-readiness', timeout=240)
        if ready['status'] != 'ready':
            raise ValueError('device_not_ready:' + ready['reason'])
        state['boot_id'] = ready['boot_id']
        device_started = True
        commands.checked('logcat-clear', 'logcat', '-c')
        for role, relative in APK_PATHS.items():
            commands.checked('install-' + role, 'install', '-r', str(incoming / relative), timeout=120)
        commands.checked('clear-app', 'shell', 'pm', 'clear', APP)
        if (output / 'clear-app.stdout.txt').read_text().strip() != 'Success':
            raise ValueError('app_clear_not_confirmed')
        code = commands.adb('instrumentation', 'shell', 'am', 'instrument', '-w', '-r',
                            '-e', 'package', PACKAGE, '-e', 'scanRequireTorch', 'false',
                            APP + '.test/androidx.test.runner.AndroidJUnitRunner', timeout=600)
        result = parse_instrumentation((output / 'instrumentation.stdout.txt').read_text(encoding='utf-8', errors='replace'),
                                       (output / 'instrumentation.stderr.txt').read_text(encoding='utf-8', errors='replace'), code)
        problems.extend(result['problems'])
        expected = source_contract(ROOT, SCAN_CLASSES)['classes']
        observed = {(case['class'], case['method']) for case in result['cases']}
        for name, methods in expected.items():
            for method in methods:
                if (name, method) not in observed:
                    problems.append('required_scan_test_missing:' + name + '#' + method)
        for kind, class_name in [('camera', 'AndroidScanCameraTest'), ('picker', 'ScanToolsUserPathTest')]:
            selected = [case for case in result['cases'] if case['class'] == PACKAGE + '.' + class_name]
            state[kind + '_result'] = 'passed' if selected and all(case['started'] and case['code'] == 0 for case in selected) else 'failed'
            if not selected:
                problems.append(kind + '_tests_did_not_run')
    except (Blocked, OSError, ValueError, KeyError, subprocess.SubprocessError) as exc:
        problems.append(str(exc))
    finally:
        if device_started:
            # 不采集二维码界面；保留系统与应用故障日志，不能关闭 ANR 或吞掉系统故障。
            for label, args in [('logcat', ['logcat', '-b', 'all', '-d', '-v', 'threadtime']),
                                ('camera-service', ['shell', 'dumpsys', 'media.camera']),
                                ('final-boot-id', ['shell', 'cat', '/proc/sys/kernel/random/boot_id'])]:
                if commands.adb(label, *args) != 0:
                    problems.append('collection_failed:' + label)
            log = output / 'logcat.stdout.txt'
            if log.exists():
                faults = faults_from_log(log.read_text(encoding='utf-8', errors='replace'))
                dump(output / 'system-faults.json', [vars(fault) for fault in faults])
                if faults:
                    problems.append('system_or_product_fault_during_scan')
            boot = output / 'final-boot-id.stdout.txt'
            if not boot.exists() or boot.read_text().strip() != state.get('boot_id'):
                problems.append('device_rebooted_during_scan')
        state.update(status='failed' if problems else 'passed', problems=sorted(set(problems)), instrumentation=result)
        dump(output / 'result.json', state)
        write_junit(output / 'scan-junit.xml', result, state['problems'])
    return 1 if problems else 0


def record_workflow_failure(output):
    path = output / 'result.json'
    source = path if path.is_file() else output / 'collection-state.json'
    state = json.loads(source.read_text(encoding='utf-8'))
    state['status'] = 'failed'
    state.setdefault('problems', []).append('workflow_or_scan_incomplete')
    dump(path, state)
    write_junit(output / 'scan-junit.xml', state.get('instrumentation', {}), state['problems'])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='action', required=True)
    run = commands.add_parser('run')
    run.add_argument('--incoming', type=Path, required=True)
    run.add_argument('--output', type=Path, required=True)
    run.add_argument('--serial', required=True)
    failed = commands.add_parser('record-failure')
    failed.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if args.action == 'record-failure':
        record_workflow_failure(args.output)
        return 1
    return execute(args.incoming, args.output, args.serial)


if __name__ == '__main__':
    raise SystemExit(main())
