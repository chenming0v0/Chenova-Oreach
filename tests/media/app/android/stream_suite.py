#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-only
"""原13轮之后保留3轮首次配置，并追加同批准S1；失败仍归档并继续收集。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys

from stream_evidence import ROOT, FORMAL_CASE, STOP_CASE, source_manifest, validate_run, require
from stream_change_evidence import POSITIVE, PROJECTION_STOP, PHASE_STOP, CASES as CURRENT_CASES
from stream_change_evidence import source_manifest as current_source_manifest, validate_run as validate_current_run
from stream_change_pair import STOP_PHASES, REVOKE_STAGES, STREAM_FPS
from instrumentation_contract import apk_record, dump, identity, source_contract

SCENARIOS = ((FORMAL_CASE, False), (FORMAL_CASE, True), (STOP_CASE, False))


def scenarios(args):
    defaults = dict(stop_phase='awaiting_receipts', revoke_stage='input_paused', stream_fps=30)
    values = [(case, audio, defaults.copy()) for case, audio in SCENARIOS]
    values.extend((POSITIVE, audio, defaults.copy()) for audio in (False, True))
    stages = args.revoke_stage or ['input_paused']
    phases = args.stop_phase or ['awaiting_receipts']
    require(len(set(stages)) == len(stages) and len(set(phases)) == len(phases), '重复的S1验收阶段')
    for stage in stages:
        fps = 30 if stage == 'input_paused' else args.stream_fps
        require(stage == 'input_paused' or fps != 30, '非默认重配阶段需要真实能力支持的不同FPS')
        values.append((PROJECTION_STOP, False, dict(defaults, revoke_stage=stage, stream_fps=fps)))
    values.extend((PHASE_STOP, False, dict(defaults, stop_phase=phase)) for phase in phases)
    return values


def verify_producer(args, path):
    producer = json.loads(path.read_text(encoding='utf-8'))
    expected = dict(identity(os.environ), contract=source_contract(ROOT),
                    apks={'app': apk_record(args.app_apk), 'tests': apk_record(args.test_apk)})
    require(producer == expected, 'client APK producer source/run/method/JNI differs')
    checkout = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    require(checkout == expected['source_sha'], 'configuration checkout differs from run SHA')
    return producer


def bind(args):
    # producer或APK失败仍保留输入，来源校验只使用当前实际字节。
    for kind, path in (('app', args.app_apk), ('tests', args.test_apk), ('producer', args.producer)):
        if path is not None and path.is_file():
            shutil.copyfile(path, args.output / (kind + ('.json' if kind == 'producer' else '.apk')))
    source = source_manifest(ROOT, os.environ, args.app_apk, args.test_apk)
    current = current_source_manifest(ROOT, os.environ, args.app_apk, args.test_apk)
    dump(args.output / 'stream-source.json', source)
    dump(args.output / 'current-stream-source.json', current)
    dump(args.output / 'producer-media-apks.json', verify_producer(args, args.producer))
    for name in source['files'].keys() | current['files'].keys():
        target = args.output / 'sources' / name
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(ROOT / name, target)
    dump(args.output / 'suite-status.json', dict(status='pending', scenarios=[], binding=identity(os.environ)))


def run(args):
    results, errors = [], []
    verify_producer(args, args.output / 'producer-media-apks.json')
    for name, manifest in (('stream-source.json', source_manifest), ('current-stream-source.json', current_source_manifest)):
        source = manifest(ROOT, os.environ, args.app_apk, args.test_apk)
        require(source == json.loads((args.output / name).read_text()), 'configuration source changed after producer verification: ' + name)
    for case, audio, options in scenarios(args):
        root = args.output / case / f'audio-{str(audio).lower()}'
        if case == PHASE_STOP:
            root /= 'phase-' + options['stop_phase']
        elif case == PROJECTION_STOP:
            root /= f"stage-{options['revoke_stage']}-fps-{options['stream_fps']}"
        root.mkdir(parents=True, exist_ok=True)
        command = [sys.executable, '-B', str(ROOT / 'tests/media/app/android/cloud_pair.py'),
                   '--host', args.host, '--client', args.client, '--app-apk', str(args.app_apk), '--test-apk', str(args.test_apk),
                   '--case', case, '--enable-host-accessibility', '--output', str(root)]
        if case in CURRENT_CASES:
            for key, value in options.items():
                command.extend(['--' + key.replace('_', '-'), str(value)])
        if audio:
            command.append('--audio')
        code, validation = None, None
        try:
            with (root / 'runner.log').open('wb') as output:
                code = subprocess.run(command, stdout=output, stderr=subprocess.STDOUT, timeout=1200).returncode
            require(code == 0, 'configuration runner did not exit zero')
            status = json.loads((root / 'run-status.json').read_text(encoding='utf-8'))
            require(status['audio_requested'] is audio, 'configuration audio scenario changed')
            if case in CURRENT_CASES:
                validation = validate_current_run(root, status, case=case, environment=os.environ,
                    app_apk=args.app_apk, test_apk=args.test_apk, **options)
            else:
                validation = validate_run(root, status, case=case, environment=os.environ, app_apk=args.app_apk, test_apk=args.test_apk)
        except Exception as failure:
            errors.append(f'{case}/audio-{audio}/{options}: {type(failure).__name__}: {failure}')
        # runner退出、二次逐方法核验完成后，封存最终日志与归档摘要。
        (root / 'SHA256SUMS').write_text(''.join(
            f'{hashlib.sha256(path.read_bytes()).hexdigest()}  {path.name}\n'
            for path in sorted(root.iterdir()) if path.is_file() and path.name != 'SHA256SUMS'), encoding='utf-8', newline='\n')
        results.append({'case': case, 'audio': audio, 'options': options, 'exit_code': code, 'validation': validation})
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
    parser.add_argument('--stop-phase', action='append', choices=STOP_PHASES)
    parser.add_argument('--revoke-stage', action='append', choices=REVOKE_STAGES)
    parser.add_argument('--stream-fps', type=int, choices=STREAM_FPS, default=30)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    try:
        return bind(args) if args.action == 'bind' else run(args)
    except Exception as failure:
        dump(args.output / 'suite-status.json', dict(status='failed', error=f'{type(failure).__name__}: {failure}', binding=identity(os.environ)))
        raise


if __name__ == '__main__':
    raise SystemExit(main())
