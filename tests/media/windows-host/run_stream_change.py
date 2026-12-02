# SPDX-License-Identifier: AGPL-3.0-only
"""两台真正云端Windows运行同候选Engine；双端完成后独立验收原始证据。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tomllib
import time
from stream_change_evidence import verify_directory, read_ack_capture

ROOT = Path(__file__).resolve().parents[3]
CONTRACT = 'dc900a0e5c7e79733f580f946cfe52a2ec3be6d4'
MAIN = 'io.github.chenming0v0.oreach.desktop.media.shared.WindowsCurrentStreamCloud'


def cloud_guard():
    if (os.name != 'nt' or os.environ.get('GITHUB_ACTIONS') != 'true' or
            os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted' or
            os.environ.get('COMPUTERNAME', '').lower() == 'hei1491'):
        raise RuntimeError('只能在真正GitHub hosted Windows执行，禁止本机运行或伪造runner环境')


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def run(args):
    cloud_guard()
    sys.path.insert(0, str(ROOT/'scripts/release_media'))
    from common import identity, match_identity, read
    for path in (args.install, args.private_data, args.exchange, args.output, args.producer):
        if not path.is_absolute():
            raise ValueError('所有输入目录/文件须为绝对路径')
    if not args.exchange.is_dir() or not args.producer.is_file():
        raise ValueError('需要独占双机交换目录及同候选producer清单')
    source = os.environ['GITHUB_SHA']
    for sha in (source, args.runtime_sha, args.ornova_profile_sha):
        if not re.fullmatch('[0-9a-f]{40}', sha):
            raise ValueError('合同/运行提交须使用完整SHA')
    if subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip() != source:
        raise ValueError('checkout不是当前候选')
    for sha in (CONTRACT, args.runtime_sha):
        subprocess.run(['git', 'merge-base', '--is-ancestor', sha, source], cwd=ROOT, check=True)
    dependencies = tomllib.loads((ROOT/'engine/Cargo.toml').read_text(encoding='utf-8'))['workspace']['dependencies']
    profiles = [v.get('rev') for v in dependencies.values() if isinstance(v, dict) and 'Chenova-Ornova' in v.get('git', '')]
    if profiles != [args.ornova_profile_sha]:
        raise ValueError('实际Ornova依赖pin与给定profile提交不一致')
    producer = read(args.producer)
    match_identity(producer, identity(args.producer_run, args.producer_attempt))
    files = [args.install/'resources/native'/name for name in ('oreach_engine.dll', 'oreach_media_client.dll', 'oreach_windows_media.dll')]
    files += [args.install/'resources/media/sunshine/sunshine.exe']
    if not all(p.is_file() for p in files):
        raise ValueError('缺少同候选真实引擎/客户端/Sunshine产物')
    args.output.mkdir(parents=True, exist_ok=False)
    args.private_data.mkdir(parents=True, exist_ok=True)
    init = args.output/'stream-change.init.gradle'
    init.write_text('''gradle.projectsEvaluated {
    def p = gradle.rootProject.project(':desktopApp')
    p.tasks.register('windowsCurrentStreamCloud', JavaExec) {
        dependsOn p.tasks.named('testClasses')
        classpath = p.sourceSets.test.runtimeClasspath
        mainClass = '%s'
        jvmArgs '--enable-native-access=ALL-UNNAMED', '-Dfile.encoding=UTF-8'
    }
}
''' % MAIN, encoding='utf-8', newline='\n')
    env = os.environ.copy()
    env.update(OREACH_STREAM_ROLE=args.role, OREACH_STREAM_EXCHANGE=str(args.exchange), OREACH_STREAM_OUTPUT=str(args.output),
               OREACH_MEDIA_INSTALL_ROOT=str(args.install), OREACH_MEDIA_PRIVATE_DATA=str(args.private_data),
               OREACH_MEDIA_ADVERTISE_IP=args.advertise_ip or '')
    if args.capture_result_ack and args.role == 'client':
        ack_directory = args.output/'ack'
        ack_directory.mkdir()
        env.update(OREACH_STREAM_ACK_DIR=str(ack_directory), OREACH_STREAM_ACK_SOURCE_SHA=source,
                   OREACH_STREAM_ACK_RUN_ID=os.environ['GITHUB_RUN_ID'],
                   OREACH_STREAM_ACK_RUN_ATTEMPT=os.environ['GITHUB_RUN_ATTEMPT'])
    report = dict(status='failed', role=args.role, source_sha=source, contract_sha=CONTRACT,
                  run_id=os.environ['GITHUB_RUN_ID'], run_attempt=os.environ['GITHUB_RUN_ATTEMPT'],
                  runtime_sha=args.runtime_sha, ornova_profile_sha=args.ornova_profile_sha,
                  producer_sha256=digest(args.producer), producer=producer, skips=0,
                  binaries={str(p.relative_to(args.install)): digest(p) for p in files})
    try:
        with (args.output/'engine-cloud.log').open('w', encoding='utf-8') as log:
            result = subprocess.run(['cmd.exe', '/d', '/s', '/c', 'gradlew.bat', '-I', str(init),
                ':desktopApp:windowsCurrentStreamCloud', '--rerun-tasks', '--no-daemon'], cwd=ROOT, env=env,
                stdout=log, stderr=subprocess.STDOUT, timeout=600, check=False)
        report['exit_code'] = result.returncode
        if result.returncode:
            raise RuntimeError('真实Engine双切或资源回收失败；检查engine-cloud.log')
        role = read(args.output/f'{args.role}-result.json')
        if role.get('source_sha') != source or role.get('closed') is not True:
            raise ValueError('缺少同候选完整Stop结果')
        if args.capture_result_ack and args.role == 'client':
            deadline = time.monotonic() + 5
            while not list(ack_directory.glob('*.closed.json')) and time.monotonic() < deadline:
                time.sleep(0.05)
            captures = list(ack_directory.glob('*.jsonl'))
            if len(captures) != 1:
                raise ValueError('本次客户端必须有且仅有一个Auth的原始ACK采集文件')
            acks = read_ack_capture(captures[0], source, report['run_id'], report['run_attempt'])
            if any(a['session_id'] != role['session_id'] for a in acks):
                raise ValueError('ACK采集与实际双切会话不一致')
            report['ack_log'] = captures[0].relative_to(args.output).as_posix()
        report['status'] = 'role_completed_awaiting_pair_verification'
    except Exception as error:
        report['error'] = str(error)
        raise
    finally:
        report['artifacts'] = {p.relative_to(args.output).as_posix(): digest(p) for p in args.output.rglob('*') if p.is_file() and p.name != 'runner.json'}
        (args.output/'runner.json').write_text(json.dumps(report, ensure_ascii=False, indent=2)+'\n', encoding='utf-8', newline='\n')


def main():
    p = argparse.ArgumentParser(description=__doc__)
    sub = p.add_subparsers(dest='action', required=True)
    r = sub.add_parser('run')
    r.add_argument('--role', required=True, choices=('host', 'client'))
    for name in ('install', 'private-data', 'exchange', 'output', 'producer'):
        r.add_argument('--'+name, type=Path, required=True)
    for name in ('runtime-sha', 'ornova-profile-sha', 'producer-run', 'producer-attempt'):
        r.add_argument('--'+name, required=True)
    r.add_argument('--advertise-ip')
    r.add_argument('--capture-result-ack', action='store_true', help='显式启用当前客户端Auth的原始ACK采集')
    v = sub.add_parser('verify')
    for name in ('client', 'host', 'ack-log', 'output'):
        v.add_argument('--'+name, type=Path, required=True)
    v.add_argument('--source-sha', required=True)
    args = p.parse_args()
    if args.action == 'run':
        if args.role == 'host' and not args.advertise_ip:
            p.error('host需要另一台云机可达的--advertise-ip')
        run(args)
    else:
        result = dict(status='failed', source_sha=args.source_sha)
        args.output.write_text(json.dumps(result)+'\n', encoding='utf-8', newline='\n')
        try:
            result = verify_directory(args.client, args.host, args.ack_log, args.source_sha)
        except Exception as error:
            result['error'] = str(error)
            raise
        finally:
            args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2)+'\n', encoding='utf-8', newline='\n')
        print(json.dumps(result))


if __name__ == '__main__':
    main()
