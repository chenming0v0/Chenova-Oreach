# SPDX-License-Identifier: AGPL-3.0-only
"""固定包长证明：原始来源、生产装配、受控补丁实际结果逐项拒绝漂移。"""
import argparse
import json
from pathlib import Path
import re
from source_patch import apply, digest

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[3]


def require_hash(raw, expected, name):
    if digest(raw) != expected:
        raise ValueError(f'包长依据变化，必须精确重审并重绑: {name}')


def verify(sources: Path, repo: Path = REPO) -> dict:
    reference = json.loads((HERE / 'upstream-evidence.json').read_text(encoding='utf-8'))
    lock_raw = (repo / 'third_party/media/upstreams.lock.json').read_bytes()
    lock = json.loads(lock_raw)
    packages = {p['id']: p for p in lock['packages']}
    raw_sources = {}
    for expected in reference['packages']:
        name = expected['id']
        for field in ('revision', 'archive_url', 'archive_sha256', 'gitlinks', 'patch_series'):
            if packages[name][field] != expected[field]:
                raise ValueError(f'生产上游来源变化: {name}/{field}')
        raw_sources[name] = {}
        for path, sha in expected['files'].items():
            raw = (sources / name / path).read_bytes()
            require_hash(raw, sha, name + '/' + path)
            raw_sources[name][path] = raw
    if lock['windows']['ffmpeg'] != reference['windows_ffmpeg']:
        raise ValueError('Windows实际Opus所在FFmpeg包来源变化')
    for path, sha in reference['repository_files'].items():
        require_hash((repo / path).read_bytes(), sha, path)
    actual_patches = []
    for group in reference['patched_sources']:
        files = {group['prefix'] + path: raw for path, raw in raw_sources[group['package']].items()}
        changed = []
        for path in group['patches']:
            changed.extend(apply(files, (repo / path).read_bytes()))
        if changed != group['changes']:
            raise ValueError('受控补丁实际before/after变化: ' + group['name'])
        for path, sha in group['files'].items():
            require_hash(files[path], sha, group['name'] + '/' + path)
        for block in group.get('blocks', []):
            text = files[block['path']].decode('utf-8')
            start = text.index(block['first'])
            end = text.index(block['last'], start)
            require_hash(text[start:end].encode(), block['sha256'], group['name'] + '/' + block['first'])
        actual_patches.append({'name': group['name'], 'changes': changed, 'files': group['files']})
    # 只绑定生产requirements初始化，不因父装配其它段落变化扩大写集。
    for path, count in reference['requirements_files'].items():
        text = (repo / path).read_text(encoding='utf-8')
        initializers = re.findall(r'DatagramRequirements\s*\{([^}]+)\}', text)
        fields = {k: str(v) for k, v in reference['requirements'].items()}
        if len(initializers) != count or any(dict(re.findall(r'(\w+)\s*:\s*(\d+)', v)) != fields for v in initializers):
            raise ValueError('生产requirements改变: ' + path)
    return {'schema': 2, 'kind': 'verified-production-packet-source', 'passed': True,
            'native_executed': False, 'media_presented': False,
            'reference_sha256': digest((HERE / 'upstream-evidence.json').read_bytes()),
            'lock_sha256': digest(lock_raw), 'proof': reference, 'actual_patches': actual_patches,
            'requirements_source_hashes': {p: digest((repo / p).read_bytes()) for p in reference['requirements_files']}}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--sources', type=Path, required=True)
    parser.add_argument('--repo', type=Path, default=REPO)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    args.output.write_text(json.dumps(verify(args.sources, args.repo), indent=2) + '\n', encoding='utf-8', newline='\n')
