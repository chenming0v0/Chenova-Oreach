# SPDX-License-Identifier: AGPL-3.0-only
"""选择并下载最近成功生成的原生构建产物，也支持显式指定运行。"""
import argparse
import json
import os
from pathlib import Path
import subprocess
import urllib.request
from common import dump, identity, require_cloud, unzip


WORKFLOW = 'media-control2.yml'
COMPONENTS = {
    'windows': (('windows-native', 'sources-and-sunshine / windows-sunshine'),
                ('media-native-clients', 'media-windows-sunshine')),
    'arm64-v8a': (('android-dependencies (arm64-v8a)',), ('media-ndk-arm64-v8a',)),
    'x86_64': (('android-dependencies (x86_64)',), ('media-ndk-x86_64',)),
}


def api(path):
    request = urllib.request.Request('https://api.github.com/repos/' + os.environ['GITHUB_REPOSITORY'] + '/' + path,
        headers={'Authorization': 'Bearer ' + os.environ['GH_TOKEN'], 'Accept': 'application/vnd.github+json',
                 'X-GitHub-Api-Version': '2022-11-28'})
    with urllib.request.urlopen(request, timeout=60) as response:
        return json.load(response)


def iter_records(path, key):
    for page in range(1, 101):
        batch = api(path + ('&' if '?' in path else '?') + f'per_page=100&page={page}')[key]
        yield from batch
        if len(batch) < 100:
            return
    raise ValueError('GitHub分页超过发布上限')


def records(path, key):
    return list(iter_records(path, key))


def validate_run(run, run_id, attempt, workflow):
    expected = identity(run_id, attempt)
    if (str(run['id']) != expected['run_id'] or str(run['run_attempt']) != expected['run_attempt']
            or run['head_sha'] != expected['source_sha'] or run['status'] != 'completed'
            or run['repository']['full_name'] != expected['repository']
            or run.get('head_repository', {}).get('full_name') != expected['repository']
            or run['head_branch'] not in ('dev', 'main')
            or run['path'].split('@')[0] != '.github/workflows/' + workflow
            or run['event'] not in ('push', 'workflow_dispatch')):
        raise ValueError('producer仓库/SHA/分支/workflow/attempt/完成状态不符')
    return expected


def select(kind, run_id=None, attempt=None):
    kinds = tuple(COMPONENTS) if kind == 'complete' else (kind,)
    required = {'sources-and-sunshine / source-license'}
    prefixes = []
    for component in kinds:
        jobs, artifacts = COMPONENTS[component]
        required.update(jobs)
        prefixes.extend(artifacts)
    if run_id is not None:
        route = f'actions/runs/{run_id}'
        runs = (api(f'{route}/attempts/{attempt}' if attempt is not None else route),)
    else:
        if attempt is not None:
            raise ValueError('指定 attempt 时也需要指定原生构建 run ID')
        runs = iter_records(f'actions/workflows/{WORKFLOW}/runs?branch=dev', 'workflow_runs')

    for run in runs:
        if (run['path'].split('@')[0] != f'.github/workflows/{WORKFLOW}'
                or run['head_branch'] not in ('dev', 'main')
                or run['event'] not in ('push', 'workflow_dispatch')
                or (run.get('head_repository') or {}).get('full_name') != os.environ['GITHUB_REPOSITORY']):
            continue
        route = f'actions/runs/{run["id"]}'
        suffix = f'-{run["id"]}-{run["run_attempt"]}'
        available = {item['name']: item for item in iter_records(f'{route}/artifacts', 'artifacts')
                     if not item['expired']}
        if not all(prefix + suffix in available for prefix in prefixes):
            continue
        jobs = iter_records(f'{route}/attempts/{run["run_attempt"]}/jobs', 'jobs')
        succeeded = {job['name'] for job in jobs if job['conclusion'] == 'success'}
        if required <= succeeded:
            return run, {prefix: available[prefix + suffix] for prefix in prefixes}
    source = f'指定的原生构建 {run_id}' if run_id is not None else 'dev 上的原生构建'
    raise ValueError(f'{source}没有成功且未过期的必需产物：{", ".join(prefixes)}')


def fetch(run, artifacts, output):
    output.mkdir(parents=True, exist_ok=False)
    repository = os.environ['GITHUB_REPOSITORY']
    for prefix, artifact in artifacts.items():
        archive = output / (prefix + '.zip')
        with archive.open('xb') as target:
            subprocess.run(['gh', 'api', f'repos/{repository}/actions/artifacts/{artifact["id"]}/zip'],
                           stdout=target, check=True)
        unzip(archive, output / prefix)
    dump(output / 'producer.json', dict(repository=repository, source_sha=run['head_sha'],
                                        run_id=str(run['id']), run_attempt=str(run['run_attempt'])))


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--run', type=int, default=os.environ.get('PRODUCER_RUN') or None)
    p.add_argument('--attempt', type=int, default=os.environ.get('PRODUCER_ATTEMPT') or None)
    p.add_argument('--kind', choices=[*COMPONENTS, 'complete'], required=True)
    p.add_argument('--output', type=Path)
    a = p.parse_args()
    if a.kind != 'complete' and a.output is None:
        p.error('下载原生包需要 --output')
    require_cloud()
    producer, selected = select(a.kind, a.run, a.attempt)
    if a.output is not None:
        fetch(producer, selected, a.output)
    else:
        print(f'run={producer["id"]}\nattempt={producer["run_attempt"]}')
