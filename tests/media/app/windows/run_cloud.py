# SPDX-License-Identifier: AGPL-3.0-only
"""只在真正GitHub云端编译/执行正式Windows媒体页测试。"""
import argparse
import json
import os
from pathlib import Path
import subprocess


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--role', required=True, choices=['host', 'client', 'unit'])
    parser.add_argument('--install', type=Path, required=True)
    parser.add_argument('--private-data', type=Path, required=True)
    parser.add_argument('--evidence', type=Path, required=True)
    parser.add_argument('--exchange', type=Path)
    parser.add_argument('--advertise-ip')
    args = parser.parse_args()
    if (os.getenv('GITHUB_ACTIONS') != 'true' or os.getenv('RUNNER_ENVIRONMENT') != 'github-hosted'
            or os.getenv('COMPUTERNAME', '').lower() == 'hei1491' or os.name != 'nt'):
        raise SystemExit('此入口仅允许真正GitHub云端Windows执行，禁止本机runner。')
    root = Path(__file__).resolve().parents[4]
    for path in [args.install, args.private_data, args.evidence]:
        if not path.is_absolute():
            raise SystemExit('所有目录须为绝对路径。')
    for component in ['oreach_engine.dll', 'oreach_media_client.dll', 'oreach_windows_media.dll']:
        if not (args.install / 'resources/native' / component).is_file():
            raise SystemExit(f'缺少真实原生组件：{component}')
    args.private_data.mkdir(parents=True, exist_ok=True)
    args.evidence.mkdir(parents=True, exist_ok=True)
    env = os.environ.copy()
    env.update(OREACH_MEDIA_INSTALL_ROOT=str(args.install), OREACH_MEDIA_PRIVATE_DATA=str(args.private_data),
               OREACH_MEDIA_EVIDENCE=str(args.evidence))
    tests = ['*MediaModelTest', '*MediaCancellationTest', '*WindowsMediaPlatformPortTest', '*SharedMediaMappingTest',
             '*WindowsStreamConfigurationTest', '*WindowsCurrentStreamConfigurationTest',
             '*DesktopInputQueueTest', '*DesktopInputMapperTest']
    if args.role != 'unit':
        if not args.exchange or not args.exchange.is_dir():
            raise SystemExit('双云端设备需要同一独占、私有、空的交换目录。')
        if args.role == 'host' and not args.advertise_ip:
            raise SystemExit('host需要另一云端设备可达的--advertise-ip。')
        env.update(OREACH_MEDIA_APP_CLOUD='true', OREACH_MEDIA_ROLE=args.role,
                   OREACH_MEDIA_EXCHANGE=str(args.exchange), OREACH_MEDIA_ADVERTISE_IP=args.advertise_ip or '')
        tests = ['*NativeMediaWindowCloudTest']
    command = ['cmd.exe', '/d', '/s', '/c', 'gradlew.bat', ':desktopApp:test', '--rerun-tasks']
    for test in tests:
        command += ['--tests', test]
    result = subprocess.run(command, cwd=root, env=env, check=False)
    summary = {'role': args.role, 'exit_code': result.returncode, 'test_report': str(root / 'desktopApp/build/reports/tests/test'),
               'media_runtime': args.role != 'unit', 'source_sha': os.getenv('GITHUB_SHA')}
    (args.evidence / 'runner.json').write_text(json.dumps(summary, indent=2), encoding='utf-8')
    raise SystemExit(result.returncode)


if __name__ == '__main__':
    main()
