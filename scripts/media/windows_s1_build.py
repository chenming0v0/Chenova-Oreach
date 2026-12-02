# SPDX-License-Identifier: AGPL-3.0-only
"""仅云端复用正式 Windows 构建/来源收集，单次编译并封存 S1 JVM 运行包。"""
import argparse
import os
from pathlib import Path
import subprocess
import sys
from windows_s1_bundle import (ROOT, source_contract, bind_producer, stage_runtime,
                               dump, identity, require_cloud)


def run(args):
    require_cloud()
    if os.name != 'nt' or os.environ.get('RUNNER_OS') != 'Windows':
        raise ValueError('S1 完整桌面构建需要真正云端 Windows')
    source_contract()
    args.evidence.mkdir(parents=True, exist_ok=False)
    report = dict(status='failed', **identity(), commands=[])
    def execute(name, command, cwd=ROOT, env=None, stdout=None):
        log = args.evidence / (name + '.log')
        record = dict(name=name, command=[str(v) for v in command], cwd=str(cwd), log=log.name)
        report['commands'].append(record)
        with log.open('w', encoding='utf-8') as errors:
            if stdout is not None:
                with stdout.open('w', encoding='utf-8') as output:
                    result = subprocess.run(record['command'], cwd=cwd, env=env, stdout=output, stderr=errors, check=False)
            else:
                result = subprocess.run(record['command'], cwd=cwd, env=env, stdout=errors, stderr=subprocess.STDOUT, check=False)
        record['exit_code'] = result.returncode
        dump(args.evidence / 'build.json', report)
        if result.returncode:
            raise RuntimeError(name + ' 真实云端构建失败，见 ' + str(log))
    python = [sys.executable, '-B']
    cargo = ['cargo', '+1.100.1']
    target = 'x86_64-pc-windows-msvc'
    try:
        bind_producer(args.incoming, args.producer_run, args.producer_attempt)
        execute('tsnet', [*python, ROOT / 'scripts/release_media/tsnet.py', '--target', 'windows', '--output', ROOT / 'build/s1-tsnet'])
        execute('engine', [*cargo, 'build', '--locked', '--release', '--manifest-path', ROOT / 'engine/Cargo.toml', '-p', 'oreach-ffi', '--target', target])
        execute('endpoint-tests', [*cargo, 'test', '--locked', '--release', '--manifest-path', ROOT / 'engine/Cargo.toml',
                '-p', 'oreach-core', '--target', target, '--lib', 'media::manager::worker::tests'])
        metadata = args.evidence / 'cargo-metadata.json'
        execute('cargo-metadata', [*cargo, 'metadata', '--locked', '--format-version', '1', '--manifest-path', ROOT / 'engine/Cargo.toml',
                                  '--filter-platform', target], stdout=metadata)
        execute('bindings', [*cargo, 'run', '--locked', '--release', '-p', 'oreach-bindgen', '--target', target,
                '--', 'generate', '--library', f'target/{target}/release/oreach_engine.dll', '--language', 'kotlin',
                '--config', 'ffi/uniffi-desktop.toml', '--out-dir', '../desktopApp/build/generated/uniffi/kotlin', '--no-format'], cwd=ROOT / 'engine')
        (ROOT / 'dist').mkdir(exist_ok=True)
        execute('source', ['git', 'archive', '--format=zip', '--output=dist/Chenova-Oreach-v0.1.0-control2.1-source.zip', 'HEAD'])
        # S1 是 dev 的同 run 调试运行包，不发布；首轮 bootstrap 快照同样经过真实验签，这里允许它。
        execute('stage', [*python, ROOT / 'scripts/windows-stage.py', '--metadata', metadata, '--incoming', args.incoming,
                         '--work', ROOT / 'build/s1-native', '--tsnet', ROOT / 'build/s1-tsnet', '--allow-bootstrap-lock'])
        classpath = args.evidence / 'classpath.json'
        env = dict(os.environ, OREACH_S1_CLASSPATH=str(classpath))
        execute('desktop-compile', ['cmd.exe', '/d', '/s', '/c', 'gradlew.bat', '--no-daemon', '--stacktrace',
                '-I', str(ROOT / 'scripts/media/windows_s1_classpath.gradle'), ':desktopApp:stageJvmDependencies',
                ':desktopApp:windowsS1Classpath'], env=env)
        execute('jvm-licenses', [*python, ROOT / 'scripts/windows-audit.py', 'licenses',
                ROOT / 'desktopApp/build/generated/jvmDependencies', ROOT / 'desktopApp/build/generated/appResources/common/licenses/jvm'])
        execute('seal-resources', [*python, ROOT / 'scripts/release_media/seal_windows.py'])
        stage_runtime(args.output, args.incoming, classpath, args.os_window)
        report.update(status='built', runtime=str(args.output), media_e2e='not-run')
    except Exception as error:
        report['error'] = repr(error)
        raise
    finally:
        dump(args.evidence / 'build.json', report)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for name in ('incoming', 'output', 'evidence', 'os-window'):
        p.add_argument('--' + name, required=True, type=Path)
    p.add_argument('--producer-run', required=True)
    p.add_argument('--producer-attempt', required=True)
    args = p.parse_args()
    for name in ('incoming', 'output', 'evidence', 'os_window'):
        setattr(args, name, getattr(args, name).resolve())
    run(args)


if __name__ == '__main__':
    main()
