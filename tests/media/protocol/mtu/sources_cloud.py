# SPDX-License-Identifier: AGPL-3.0-only
"""托管云端下载固定原归档并执行生产来源门禁；不运行编码器或媒体。"""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import tarfile
from check_sources import HERE, REPO, verify
from source_patch import digest


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--work', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--source-sha', required=True)
    args = parser.parse_args()
    if os.environ.get('GITHUB_ACTIONS') != 'true' or os.environ.get('RUNNER_ENVIRONMENT') != 'github-hosted':
        parser.error('只允许真正GitHub托管runner下载和执行云端来源门禁')
    actual = subprocess.check_output(['git', '-C', str(REPO), 'rev-parse', 'HEAD'], text=True).strip()
    if actual != args.source_sha:
        raise ValueError('生产来源检出不是本次精确SHA')
    sys.path.insert(0, str(REPO / 'scripts/media'))
    from protocol_mtu import prepare_sources
    from source_lock import load_lock
    args.work.mkdir(parents=True, exist_ok=False)
    sources, cache = args.work / 'sources', args.work / 'archives'
    result = {'schema': 2, 'kind': 'verified-production-packet-source', 'passed': False,
              'source_sha': actual, 'run_id': os.environ['GITHUB_RUN_ID'],
              'run_attempt': os.environ['GITHUB_RUN_ATTEMPT'], 'native_executed': False,
              'media_presented': False}
    try:
        prepare_sources(load_lock(), sources, cache)
        result.update(verify(sources))
        reference = result['proof']
        result['archives'] = [{'package': p['id'], 'size': (cache / (p['id'] + '.tar.gz')).stat().st_size,
                               'sha256': digest((cache / (p['id'] + '.tar.gz')).read_bytes())}
                              for p in reference['packages']]
        snapshot = args.output.with_name('packet-bound-sources.tar.gz')
        with tarfile.open(snapshot, 'w:gz') as bundle:
            for p in reference['packages']:
                for name in p['files']:
                    bundle.add(sources / p['id'] / name, arcname='upstream/' + p['id'] + '/' + name)
            paths = set(reference['repository_files']) | set(reference['requirements_files'])
            paths.add('third_party/media/upstreams.lock.json')
            paths.update(p.relative_to(REPO).as_posix() for p in HERE.iterdir() if p.is_file())
            for name in sorted(paths):
                bundle.add(REPO / name, arcname='repository/' + name)
        result['snapshot_sha256'] = digest(snapshot.read_bytes())
    except Exception as exc:
        result.update(passed=False, error=str(exc))
        raise
    finally:
        args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8', newline='\n')


if __name__ == '__main__':
    main()
