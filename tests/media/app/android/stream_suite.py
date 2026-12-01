#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""原13轮之后的独立配置验收；每轮失败仍保留原始产物并继续收集。"""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys

from stream_evidence import ROOT, FORMAL_CASE, STOP_CASE, source_manifest, validate_run, require
from instrumentation_contract import apk_record, dump, identity, source_contract

SCENARIOS = ((FORMAL_CASE, False), (FORMAL_CASE, True), (STOP_CASE, False))


def bind(args):
    # 先保存输入；producer不匹配或APK损坏时仍保留原始失败对象。
    for kind, path in (('app', args.app_apk), ('tests', args.test_apk), ('producer', args.producer)):
        if path is not None and path.is_file():
            shutil.copyfile(path, args.output / (kind + ('.json' if kind == 'producer' else '.apk')))
    source = source_manifest(ROOT, os.environ, args.app_apk, args.test_apk)
    dump(args.output / 'stream-source.json', source)
    producer = json.loads(args.producer.read_text(encoding='utf-8'))
    expected = dict(identity(os.environ), contract=source_contract(ROOT),
                    apks={'app': apk_record(args.app_apk), 'tests': apk_record(args.test_apk)})
    require(producer == expected, 'client APK producer source/run/method/JNI differs')
    checkout = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    require(checkout == source['source_sha'], 'configuration checkout differs from run SHA')
    dump(args.output / 'producer-media-apks.json', producer)
    for name in source['files']:
        target = args.output / 'sources' / name
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(ROOT / name, target)
    dump(args.output / 'suite-status.json', dict(status='pending', scenarios=[], binding=identity(os.environ)))


def run(args):
    results, errors = [], []
    source = source_manifest(ROOT, os.environ, args.app_apk, args.test_apk)
    require(source == json.loads((args.output / 'stream-source.json').read_text()), 'configuration source changed after producer verification')
    for case, audio in SCENARIOS:
        root = args.output / case / f'audio-{str(audio).lower()}'
        root.mkdir(parents=True, exist_ok=True)
        command = [sys.executable, '-B', str(ROOT / 'tests/media/app/android/cloud_pair.py'),
                   '--host', args.host, '--client', args.client, '--app-apk', str(args.app_apk), '--test-apk', str(args.test_apk),
                   '--case', case, '--enable-host-accessibility', '--output', str(root)]
        if audio:
            command.append('--audio')
        code, validation = None, None
        try:
            with (root / 'runner.log').open('wb') as output:
                code = subprocess.run(command, stdout=output, stderr=subprocess.STDOUT, timeout=1200).returncode
            require(code == 0, 'configuration runner did not exit zero')
            status = json.loads((root / 'run-status.json').read_text(encoding='utf-8'))
            require(status['audio_requested'] is audio, 'configuration audio scenario changed')
            validation = validate_run(root, status, case=case, environment=os.environ, app_apk=args.app_apk, test_apk=args.test_apk)
        except Exception as failure:
            errors.append(f'{case}/audio-{audio}: {type(failure).__name__}: {failure}')
        results.append({'case': case, 'audio': audio, 'exit_code': code, 'validation': validation})
        dump(args.output / 'suite-status.json', dict(status='running', scenarios=results, errors=errors, binding=identity(os.environ)))
    final = dict(status='failed' if errors else 'passed', scenarios=results, errors=errors, binding=identity(os.environ),
                 pending_hardware=['non-default-mode lifecycle stages', '120/144 sustained hardware throughput'])
    dump(args.output / 'suite-status.json', final)
    print(json.dumps(final, ensure_ascii=False, indent=2))
    return int(bool(errors))


def main():
    if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted':
        raise SystemExit('配置双端编排仅允许真正GitHub hosted环境')
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=('bind', 'run'))
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--app-apk', type=Path, required=True)
    parser.add_argument('--test-apk', type=Path, required=True)
    parser.add_argument('--producer', type=Path)
    parser.add_argument('--host')
    parser.add_argument('--client')
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    try:
        return bind(args) if args.action == 'bind' else run(args)
    except Exception as failure:
        dump(args.output / 'suite-status.json', dict(status='failed', error=f'{type(failure).__name__}: {failure}', binding=identity(os.environ)))
        raise


if __name__ == '__main__':
    raise SystemExit(main())
