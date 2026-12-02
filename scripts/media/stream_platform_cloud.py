# SPDX-License-Identifier: AGPL-3.0-only
"""仅在真正云端检查原始固定源码；格式补丁只作为审阅产物。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess

ROOT = Path(__file__).resolve().parents[2]
TARGETS = {'x86_64-pc-windows-msvc', 'aarch64-linux-android', 'x86_64-linux-android'}


def git(*args):
    return subprocess.check_output(['git', '-C', str(ROOT), *args])


def required_methods():
    sources = ['tests/media/windows-host/stream_change.rs', 'engine/client/windows/src/stream_observation.rs']
    return {re.search(r'fn\s+(\w+)\s*\(', section).group(1)
            for path in sources for section in (ROOT / path).read_text(encoding='utf-8').split('#[test]')[1:]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--target', choices=sorted(TARGETS), required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted':
        raise SystemExit('只允许真正GitHub-hosted运行')
    output = args.output.resolve()
    if output.is_relative_to(ROOT) or output.exists():
        raise SystemExit('证据目录必须是源码外全新目录')
    output.mkdir(parents=True)
    evidence = {'status': 'running', 'target': args.target, 'source_sha': os.environ['GITHUB_SHA'],
                'run_id': os.environ['GITHUB_RUN_ID'], 'run_attempt': os.environ['GITHUB_RUN_ATTEMPT'],
                'runner_environment': os.environ['RUNNER_ENVIRONMENT'], 'checks': [], 'media_presented': False}

    def execute(name, command, environment=None):
        with (output / (name + '.log')).open('wb') as stream:
            run = subprocess.run(command, cwd=ROOT, env=environment, stdout=stream, stderr=subprocess.STDOUT)
        evidence['checks'].append({'name': name, 'command': command, 'exit_code': run.returncode})
        return run.returncode

    def clean():
        if git('status', '--porcelain').strip():
            raise ValueError('固定源码工作区不干净')

    try:
        clean()
        assert git('rev-parse', 'HEAD').decode().strip() == evidence['source_sha']
        paths = git('ls-files', 'engine', 'tests/media', 'scripts/media/stream_platform_cloud.py',
                    '.github/workflows/stream-platform-control2.yml').decode().splitlines()
        evidence['sources'] = {}
        for name in paths:
            raw = (ROOT / name).read_bytes()
            assert raw == git('show', evidence['source_sha'] + ':' + name), name
            evidence['sources'][name] = hashlib.sha256(raw).hexdigest()
        assert execute('rust-version', ['rustc', '+1.100.1', '--version', '--verbose']) == 0
        fmt = ['cargo', '+1.100.1', 'fmt', '--manifest-path', 'engine/Cargo.toml', '--all']
        if execute('format-check', fmt + ['--', '--check']):
            assert execute('format-proposal', fmt) == 0
            patch = git('diff', '--binary', '--', '*.rs')
            (output / 'rustfmt.diff').write_bytes(patch)
            evidence['rustfmt_diff_sha256'] = hashlib.sha256(patch).hexdigest()
            changed = git('diff', '--name-only').decode().splitlines()
            assert changed and all(name.endswith('.rs') for name in changed)
            subprocess.run(['git', 'apply', '--reverse', '--binary', '-'], input=patch, cwd=ROOT, check=True)
            clean()
        cargo = ['cargo', '+1.100.1']
        check_environment = dict(os.environ)
        if args.target.endswith('-android'):
            # 仓库既有元数据检查模式；cargo check不链接，完整NDK/APK仍由media-control2真实构建。
            check_environment['OREACH_ENGINE_BINDINGS_ONLY'] = '1'
            evidence['android_check_mode'] = 'bindings_metadata_only'
            evidence['pending_android_native_link'] = 'media-control2 / android-dependencies and android-client'
        execute('ffi-check', cargo + ['check', '--manifest-path', 'engine/Cargo.toml', '--locked',
                '--target', args.target, '-p', 'oreach-ffi', '--all-targets'], check_environment)
        if args.target == 'x86_64-pc-windows-msvc':
            execute('host-tests', cargo + ['test', '--manifest-path', 'engine/Cargo.toml', '--locked',
                    '--target', args.target, '-p', 'oreach-host-windows', '--lib', '--test', 'host_lifecycle',
                    '--', '--test-threads=1'])
            execute('client-tests', cargo + ['test', '--manifest-path', 'engine/Cargo.toml', '--locked',
                    '--target', args.target, '-p', 'oreach-windows-media', '--lib', '--', '--test-threads=1'])
            # 真实DLL加载由同源native产物门禁执行；这里检查其类型，不计为运行成功。
            execute('client-native-loading-compile', cargo + ['test', '--manifest-path', 'engine/Cargo.toml', '--locked',
                    '--target', args.target, '-p', 'oreach-windows-media', '--test', 'native_loading', '--no-run'])
            evidence['pending_native_library_execution'] = 'media-control2 / run_restart_cloud.py'
            logs = '\n'.join((output / name).read_text(encoding='utf-8', errors='replace')
                             for name in ['host-tests.log', 'client-tests.log'])
            names = required_methods()
            assert len(names) == 12
            for name in names:
                assert re.search(r'^test (?:[\w]+::)*' + re.escape(name) + r' \.\.\. ok$', logs, re.M), name
            evidence['required_stream_methods'] = sorted(names)
        clean()
        evidence['status'] = 'passed' if all(c['exit_code'] == 0 for c in evidence['checks']) else 'failed'
    except Exception as error:
        evidence.update(status='failed', error=str(error))
    finally:
        (output / 'evidence.json').write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        hashes = {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in output.iterdir() if p.is_file()}
        (output / 'sha256.json').write_text(json.dumps(hashes, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'status': evidence['status'], 'target': args.target, 'checks': evidence['checks']}, ensure_ascii=False))
    raise SystemExit(0 if evidence['status'] == 'passed' else 1)


if __name__ == '__main__':
    main()
