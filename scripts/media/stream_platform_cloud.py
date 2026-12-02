# SPDX-License-Identifier: AGPL-3.0-only
"""在云端运行实际平台编译、测试和格式检查。"""
import argparse
import json
import os
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parents[2]
TARGETS = {'x86_64-pc-windows-msvc', 'aarch64-linux-android', 'x86_64-linux-android'}


def git(*args):
    return subprocess.check_output(['git', '-C', str(ROOT), *args])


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
    evidence = {'status': 'running', 'target': args.target, 'checks': []}

    def execute(name, command, environment=None):
        with (output / (name + '.log')).open('wb') as stream:
            run = subprocess.run(command, cwd=ROOT, env=environment, stdout=stream, stderr=subprocess.STDOUT)
        evidence['checks'].append({'name': name, 'command': command, 'exit_code': run.returncode})
        return run.returncode

    try:
        fmt = ['cargo', '+1.100.1', 'fmt', '--manifest-path', 'engine/Cargo.toml', '--all']
        if execute('format-check', fmt + ['--', '--check']):
            assert execute('format-proposal', fmt) == 0
            patch = git('diff', '--binary', '--', '*.rs')
            (output / 'rustfmt.diff').write_bytes(patch)
            if patch:
                subprocess.run(['git', 'apply', '--reverse', '--binary', '-'], input=patch, cwd=ROOT, check=True)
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
        evidence['status'] = 'passed' if all(c['exit_code'] == 0 for c in evidence['checks']) else 'failed'
    except Exception as error:
        evidence.update(status='failed', error=str(error))
    finally:
        (output / 'evidence.json').write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({'status': evidence['status'], 'target': args.target, 'checks': evidence['checks']}, ensure_ascii=False))
    raise SystemExit(0 if evidence['status'] == 'passed' else 1)


if __name__ == '__main__':
    main()
