# SPDX-License-Identifier: AGPL-3.0-only
"""云端API24/37实际加载最终APK全部生产库，再执行既有平台smoke。"""
import argparse
from pathlib import Path
import re
import subprocess
import sys
sys.path.insert(0, str(Path(__file__).resolve().parent / 'release_media'))
from common import require_cloud


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--pages', required=True, choices=['4096', '16384'])
    a = p.parse_args()
    require_cloud()
    subprocess.run(['bash', 'androidApp/ci/run-smoke.sh', a.pages], check=True)
    command = ['adb', 'shell', 'am', 'instrument', '-w', '-r', '-e', 'class',
        'io.github.chenming0v0.oreach.release.ReleaseNativeLoadTest',
        'io.github.chenming0v0.oreach.control2.debug.test/androidx.test.runner.AndroidJUnitRunner']
    result = subprocess.run(command, text=True, capture_output=True, check=True)
    Path('dist/release-native-load.txt').write_text(result.stdout + result.stderr, encoding='utf-8')
    if not re.search(r'OK \(1 test\)', result.stdout) or re.search(r'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|shortMsg=', result.stdout):
        raise ValueError('最终APK实际原生加载失败，见release-native-load.txt')


if __name__ == '__main__':
    main()
