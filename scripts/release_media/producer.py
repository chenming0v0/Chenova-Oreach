# SPDX-License-Identifier: AGPL-3.0-only
"""只下载明确指定、同源码SHA的producer attempt，不搜索最近成功产物。"""
import argparse
import os
from pathlib import Path
import urllib.request
from common import dump, identity, preview, read, require_cloud, sha256, unzip


def api(path):
    request = urllib.request.Request('https://api.github.com/repos/' + os.environ['GITHUB_REPOSITORY'] + '/' + path,
        headers={'Authorization': 'Bearer ' + os.environ['GH_TOKEN'], 'Accept': 'application/vnd.github+json',
                 'X-GitHub-Api-Version': '2022-11-28'})
    import json
    with urllib.request.urlopen(request, timeout=60) as response:
        return json.load(response)


def records(path, key):
    result = []
    for page in range(1, 101):
        batch = api(path + ('&' if '?' in path else '?') + f'per_page=100&page={page}')[key]
        result.extend(batch)
        if len(batch) < 100:
            return result
    raise ValueError('GitHub分页超过发布上限')


NATIVE_INPUTS = ('engine/', 'scripts/media/', 'third_party/media/', 'licenses/media/', 'NOTICE.media.md')
# tsnet 由各消费端在自身checkout中从当前源码重建并覆盖，producer原生产物不含它，
# 因此它不应挡住“原生输入未变”的祖先producer复用判断。
NATIVE_EXEMPT = ('engine/native/tsnet/',)
# 两端的预览打包都会从当前源码重新编译这些 Rust 模块，归档只复用独立的 C/C++ 组件。
REBUILT_RUST_SOURCES = ('engine/core/src/', 'engine/tunnel/src/', 'engine/media-transport/src/')


def unchanged_native_inputs(producer_sha, current_sha):
    """预览可复用祖先SHA的原生包，前提是两者之间没有改动原生构建输入。"""
    compare = api(f'compare/{producer_sha}...{current_sha}')
    files = compare.get('files', [])
    if compare.get('status') != 'ahead' or len(files) >= 300:
        raise ValueError('producer SHA不是当前源码的祖先，或差异过大无法核对')
    changed = [name for item in files for name in (item['filename'], item.get('previous_filename'))
               if name and name.startswith(NATIVE_INPUTS) and not name.startswith(NATIVE_EXEMPT)
               and not (name.endswith('.rs') and name.startswith(REBUILT_RUST_SOURCES))]
    if changed:
        raise ValueError('producer之后原生构建输入有改动，需重新生成原生包：' + ', '.join(changed[:5]))


def validate_run(run, run_id, attempt, workflow, ancestor=False):
    expected = identity(run_id, attempt)
    if ancestor and run['head_sha'] != expected['source_sha']:
        unchanged_native_inputs(run['head_sha'], expected['source_sha'])
        expected['source_sha'] = run['head_sha']
    if (str(run['id']) != expected['run_id'] or str(run['run_attempt']) != expected['run_attempt']
            or run['head_sha'] != expected['source_sha']
            or run['repository']['full_name'] != expected['repository']
            or run.get('head_repository', {}).get('full_name') != expected['repository']
            or run['head_branch'] not in ('dev', 'main')
            or run['path'].split('@')[0] != '.github/workflows/' + workflow
            or run['event'] not in ('push', 'workflow_dispatch')):
        raise ValueError('producer仓库/SHA/分支/workflow/attempt不符')
    return expected


def fetch(run_id, attempt, kind, output):
    require_cloud()
    workflow = 'media-control2.yml'
    run = api(f'actions/runs/{run_id}/attempts/{attempt}')
    expected = validate_run(run, run_id, attempt, workflow, ancestor=preview())
    jobs = records(f'actions/runs/{run_id}/attempts/{attempt}/jobs', 'jobs')
    required = (['windows-native', 'sources-and-sunshine / windows-sunshine',
                 'sources-and-sunshine / source-license', 'sources-and-sunshine / protocol-mtu']
                if kind == 'windows' else [f'android-dependencies ({kind})',
                 'sources-and-sunshine / source-license'])
    for name in required:
        matches = [j for j in jobs if j['name'] == name]
        if len(matches) != 1 or matches[0]['conclusion'] != 'success':
            raise ValueError('producer必需job未通过：' + name)
    names = (['media-native-clients', 'media-windows-sunshine'] if kind == 'windows'
             else ['media-ndk-' + kind])
    artifacts = records(f'actions/runs/{run_id}/artifacts', 'artifacts')
    output.mkdir(parents=True, exist_ok=False)
    selected = []
    for prefix in names:
        name = f'{prefix}-{run_id}-{attempt}'
        matches = [a for a in artifacts if a['name'] == name and not a['expired']]
        if len(matches) != 1:
            raise ValueError('缺少唯一未过期artifact：' + name)
        artifact = matches[0]
        if artifact.get('workflow_run', {}).get('head_sha') != expected['source_sha']:
            raise ValueError('artifact SHA不符')
        archive = output / (prefix + '.zip')
        # gh处理签名下载重定向，避免将API令牌发送给对象存储。
        import subprocess
        with archive.open('xb') as target:
            subprocess.run(['gh', 'api', f'repos/{expected["repository"]}/actions/artifacts/{artifact["id"]}/zip'],
                           stdout=target, check=True)
        if artifact.get('digest') != 'sha256:' + sha256(archive):
            raise ValueError('GitHub artifact digest不符或缺失')
        unzip(archive, output / prefix)
        selected.append({k: artifact[k] for k in ('id', 'name', 'digest', 'size_in_bytes')})
    dump(output / 'producer.json', dict(expected, artifacts=selected, required_jobs=required))


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--run', required=True, type=int)
    p.add_argument('--attempt', required=True, type=int)
    p.add_argument('--kind', choices=['windows', 'arm64-v8a', 'x86_64'], required=True)
    p.add_argument('--output', type=Path, required=True)
    a = p.parse_args()
    fetch(a.run, a.attempt, a.kind, a.output)
