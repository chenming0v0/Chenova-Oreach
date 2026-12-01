# SPDX-License-Identifier: AGPL-3.0-only
"""复用同次云端构建 APK，在独立 API34 AVD 执行扫码验收并保留失败证据。"""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys

from scan_contract import (ROOT, APK_PATHS, IDENTITY_KEYS, apk_records, dump, parse_instrumentation,
                           source_contract, verify_apks, write_junit)

sys.path.insert(0, str(ROOT / 'scripts/media'))
from android_device_readiness import check_device
from android_device_readiness_io import Blocked, identity_from_env, require_hosted
from android_device_readiness_diagnostics import faults_from_log
from provenance import checksum_directory

APP = 'io.github.chenming0v0.oreach.control2.debug'
MANIFEST = Path('build/media-app-logs/scan-apks.json')


def identity():
    require_hosted()
    info = identity_from_env(os.environ, 'emulator-5554', 'pre-case', 'scan')
    checkout = subprocess.run(['git', '-C', str(ROOT), 'rev-parse', 'HEAD'], capture_output=True, text=True, check=True).stdout.strip()
    if checkout != info['source_sha']:
        raise ValueError('checkout_source_mismatch')
    subprocess.run(['git', '-C', str(ROOT), 'diff', '--exit-code', 'HEAD', '--',
                    'androidApp/src', 'app/src', 'tests/media/android-client',
                    '.github/workflows/media-control2.yml', 'scripts/media'], check=True, capture_output=True)
    return {key: info[key] for key in IDENTITY_KEYS}


def bind_apks():
    info = identity()
    contract = source_contract()
    # 构建完成后立即绑定源码与两个 APK；消费端重新计算全部 hash。
    manifest = dict(schema_version=1, stage='scan-apks-built', **info,
                    runner_environment=os.environ['RUNNER_ENVIRONMENT'],
                    contract=contract, apks=apk_records(ROOT))
    (ROOT / MANIFEST).parent.mkdir(parents=True, exist_ok=True)
    dump(ROOT / MANIFEST, manifest)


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
    # 此边界位于所有 ADB 调用之前，本机静态/mock 只调用纯函数。
    info = identity()
    output.mkdir(parents=True, exist_ok=True)
    problems, result = [], {}
    state = dict(schema_version=1, **info, status='pending', execution='github-hosted', serial=serial,
                 android_api=34, android_abi='x86_64', scan_require_torch=False,
                 torch_hardware='pending_hardware_scanRequireTorch_true',
                 camera_result='not_run', picker_result='not_run')
    dump(output / 'result.json', state)
    commands = Commands(output, serial)
    device_started = False
    try:
        contract = source_contract()
        dump(output / 'source-contract.json', contract)
        manifest = json.loads((incoming / MANIFEST).read_text(encoding='utf-8'))
        verify_apks(manifest, info, incoming, contract)
        shutil.copy2(incoming / MANIFEST, output / 'apk-build-info.json')
        state['apks'] = manifest['apks']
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
                            '-e', 'class', ','.join(contract['classes']), '-e', 'scanRequireTorch', 'false',
                            APP + '.test/androidx.test.runner.AndroidJUnitRunner', timeout=600)
        result = parse_instrumentation((output / 'instrumentation.stdout.txt').read_text(encoding='utf-8', errors='replace'),
                                       (output / 'instrumentation.stderr.txt').read_text(encoding='utf-8', errors='replace'), code, contract)
        problems.extend(result['problems'])
        for kind, class_name in [('camera', 'AndroidScanCameraTest'), ('picker', 'ScanToolsUserPathTest')]:
            selected = [case for case in result['cases'] if case['class'].endswith('.' + class_name)]
            state[kind + '_result'] = 'passed' if selected and all(case['started'] and case['code'] == 0 for case in selected) else 'failed'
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
        checksum_directory(output)
    return 1 if problems else 0


def verify_recorded(output, state):
    """最终归档前重新从原始日志验收，缺失文件或孤立的 passed 字段不能通过。"""
    def read(name):
        return json.loads((output / name).read_text(encoding='utf-8'))
    contract = source_contract()
    if read('source-contract.json') != contract:
        raise ValueError('recorded_source_contract_mismatch')
    setup, built, ready = read('collection-state.json'), read('apk-build-info.json'), read('device-readiness/result.json')
    if any(not state.get(key) or any(other.get(key) != state[key] for other in (setup, built, ready)) for key in IDENTITY_KEYS):
        raise ValueError('recorded_source_identity_mismatch')
    if (built.get('contract') != contract or built.get('apks') != state.get('apks')
            or ready.get('status') != 'ready' or ready.get('execution') != 'github-hosted'
            or ready.get('boot_id') != state.get('boot_id') or state.get('execution') != 'github-hosted'):
        raise ValueError('recorded_setup_incomplete')
    records = read('commands.json')
    required = {'logcat-clear', 'install-app', 'install-tests', 'clear-app', 'instrumentation',
                'logcat', 'camera-service', 'final-boot-id'}
    if len(records) != len(required) or {row['label'] for row in records} != required or any(row['returncode'] != 0 for row in records):
        raise ValueError('recorded_commands_incomplete')
    for row in records:
        for stream in ('stdout', 'stderr'):
            if not (output / row[stream]).is_file():
                raise ValueError('recorded_stream_missing:' + row['label'])
    parsed = parse_instrumentation((output / 'instrumentation.stdout.txt').read_text(encoding='utf-8'),
                                  (output / 'instrumentation.stderr.txt').read_text(encoding='utf-8'), 0, contract)
    if parsed['problems'] or parsed != state.get('instrumentation'):
        raise ValueError('recorded_instrumentation_mismatch')
    if (read('system-faults.json') or faults_from_log((output / 'logcat.stdout.txt').read_text(encoding='utf-8', errors='replace'))
            or (output / 'final-boot-id.stdout.txt').read_text().strip() != state.get('boot_id')):
        raise ValueError('recorded_device_fault')
    write_junit(output / 'scan-junit.xml', parsed, [])


def seal(output, job_status):
    """即使下载、启动 AVD 或 runner action 失败，也将 pending 转成失败并封存现有证据。"""
    output.mkdir(parents=True, exist_ok=True)
    path = output / 'result.json'
    initial = output / 'collection-state.json'
    state = json.loads(initial.read_text(encoding='utf-8')) if initial.exists() else {'status': 'not_run'}
    if path.exists():
        try:
            state = json.loads(path.read_text(encoding='utf-8'))
        except ValueError:
            state.update(status='failed', problems=['invalid_result_json'])
    verified = state.get('status') == 'passed' and job_status == 'success'
    if verified:
        try:
            verify_recorded(output, state)
        except (OSError, ValueError, KeyError) as exc:
            verified = False
            state.setdefault('problems', []).append('recorded_evidence_invalid:' + str(exc))
    if not verified:
        state['status'] = 'failed'
        state.setdefault('problems', []).append('workflow_or_scan_incomplete:' + job_status)
        write_junit(output / 'scan-junit.xml', state.get('instrumentation', {}), state['problems'])
    state['job_status'] = job_status
    state.setdefault('camera_result', 'not_run')
    state.setdefault('picker_result', 'not_run')
    state.setdefault('torch_hardware', 'pending_hardware_scanRequireTorch_true')
    dump(path, state)
    if initial.exists():
        collection = json.loads(initial.read_text(encoding='utf-8'))
        collection.update(status=state['status'], job_status=job_status)
        dump(initial, collection)
    checksum_directory(output)
    return 0 if verified else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='action', required=True)
    commands.add_parser('bind-apks')
    run = commands.add_parser('run')
    run.add_argument('--incoming', type=Path, required=True)
    run.add_argument('--output', type=Path, required=True)
    run.add_argument('--serial', required=True)
    finish = commands.add_parser('seal')
    finish.add_argument('--output', type=Path, required=True)
    finish.add_argument('--job-status', required=True)
    args = parser.parse_args()
    if args.action == 'bind-apks':
        bind_apks()
        return 0
    if args.action == 'seal':
        return seal(args.output, args.job_status)
    return execute(args.incoming, args.output, args.serial)


if __name__ == '__main__':
    raise SystemExit(main())
