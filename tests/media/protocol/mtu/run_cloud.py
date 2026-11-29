# SPDX-License-Identifier: AGPL-3.0-only
"""仅在GitHub托管云端编译、执行固定上游Opus/ENet真实包长验证。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
from check_sources import verify


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--sources', type=Path, required=True)
    parser.add_argument('--work', type=Path, required=True)
    args = parser.parse_args()
    if (os.environ.get('GITHUB_ACTIONS') != 'true'
            or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted'
            or os.environ.get('COMPUTERNAME', '').lower() == 'hei1491'):
        parser.error('仅真正GitHub托管runner，禁止本机或自托管运行')
    sources = args.sources.resolve()
    evidence = verify(sources)
    work = args.work.resolve()
    work.mkdir(parents=True, exist_ok=False)
    here = Path(__file__).resolve().parent
    result = {'schema': 1, 'kind': 'upstream-mtu', 'passed': False, 'media_presented': False,
              'run_id': os.environ.get('GITHUB_RUN_ID'), 'run_attempt': os.environ.get('GITHUB_RUN_ATTEMPT'),
              'sources': evidence, 'files': {p.name: hashlib.sha256(p.read_bytes()).hexdigest()
                                          for p in here.iterdir() if p.is_file()}, 'steps': []}
    try:
        for label, command in [
            ('configure', ['cmake', '-S', str(here), '-B', str(work/'build'), f'-DSOURCES={sources}', '-DCMAKE_BUILD_TYPE=Release']),
            ('build', ['cmake', '--build', str(work/'build'), '--config', 'Release', '--parallel', '2']),
            ('test', ['ctest', '--test-dir', str(work/'build'), '-C', 'Release', '-V', '--no-tests=error']),
        ]:
            with (work/f'{label}.log').open('w', encoding='utf-8') as log:
                process = subprocess.run(command, stdout=log, stderr=subprocess.STDOUT, timeout=1200)
            result['steps'].append({'name': label, 'exit_code': process.returncode})
            process.check_returncode()
        text = (work/'test.log').read_text(encoding='utf-8')
        if ('"fec_udp_max":1320' not in text or '"negotiated_mtu":900' not in text
                or '"negotiated_mtu":1400' not in text or '"negotiated_mtu":576' not in text):
            raise RuntimeError('缺少实际上界/MTU协商证据')
        result['passed'] = True
    finally:
        (work/'result.json').write_text(json.dumps(result, indent=2)+'\n', encoding='utf-8')


if __name__ == '__main__':
    main()
