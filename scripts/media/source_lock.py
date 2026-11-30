# SPDX-License-Identifier: AGPL-3.0-only
import hashlib
import json
from pathlib import Path
import re
from archive_io import safe_path, https_url, sha256

REPO = Path(__file__).resolve().parents[2]
DEFAULT_LOCK = REPO / 'third_party/media/upstreams.lock.json'
PATCH_LICENSE = 'GPL-3.0-only'
GPL_PATCH_BINDINGS = {
    'third_party/media/patches/moonlight/0001-embedded-identity-pinning.patch': {
        'component': 'moonlight-embedded', 'target': 'sources/moonlight-embedded',
        'target_prefix': 'moonlight-embedded/'},
    'third_party/media/patches/moonlight/0002-common-c-lifetime-route.patch': {
        'component': 'moonlight-common-c', 'target': 'sources/moonlight-common-c',
        'target_prefix': 'moonlight-common-c/'},
    'third_party/media/patches/sunshine-android/0001-android-platform-lifecycle.patch': {
        'component': 'sunshine', 'target': 'prepared/sunshine-android-base', 'target_prefix': 'src/'},
    'third_party/media/patches/sunshine-android/0002-stream-rtsp-dependency.patch': {
        'component': 'sunshine', 'target': 'prepared/sunshine-android-base', 'target_prefix': 'src/'},
}


def _validate_patch_binding(record, packages, lock):
    expected = GPL_PATCH_BINDINGS[record['path']]
    component_id = record.get('component')
    component = packages.get(component_id)
    if component_id != expected['component'] or component is None:
        raise ValueError(f'补丁来源组件不匹配：{record["path"]}')
    if record.get('target') != expected['target']:
        raise ValueError(f'补丁目标树不匹配：{record["path"]}')
    if record.get('source_revision') != component['revision']:
        raise ValueError(f'补丁来源修订不匹配：{record["path"]}')
    if record.get('license') != PATCH_LICENSE or record.get('source_license') != component['license']:
        raise ValueError(f'补丁许可与固定来源许可不匹配：{record["path"]}')
    if component['license'] not in ('GPL-3.0-only', 'GPL-3.0-or-later'):
        raise ValueError(f'补丁目标组件不是已锁定的 GPLv3 来源：{record["path"]}')
    if expected['target'].startswith('prepared/'):
        if lock.get('android_host', {}).get('sunshine_base') != expected['target']:
            raise ValueError(f'Android Sunshine 准备树与补丁目标不匹配：{record["path"]}')
    elif expected['target'] != f'sources/{component["source_subdir"]}':
        raise ValueError(f'补丁来源目录与组件不匹配：{record["path"]}')
    patch_path = REPO / record['path']
    lines = patch_path.read_bytes().splitlines()
    if not lines or lines[0] != f'# SPDX-License-Identifier: {PATCH_LICENSE}'.encode():
        raise ValueError(f'补丁文件头 SPDX 与来源锁不匹配：{record["path"]}')
    targets = [line[6:].split(b'\t', 1)[0].decode('utf-8') for line in lines if line.startswith(b'+++ b/')]
    if not targets or any(not target.startswith(expected['target_prefix']) for target in targets):
        raise ValueError(f'补丁文件目标路径与固定组件不匹配：{record["path"]}')


def load_lock(path=DEFAULT_LOCK):
    path = Path(path)
    data = json.loads(path.read_text(encoding='utf-8'))
    if data['schema'] != 1 or not data['packages']:
        raise ValueError('不支持或为空的来源锁')
    packages = {}
    directories = set()
    for p in data['packages']:
        if not re.fullmatch(r'[a-z0-9][a-z0-9._-]*', p['id']) or p['id'] in packages:
            raise ValueError('来源 id 重复或无效')
        if not re.fullmatch('[a-f0-9]{40}', p['revision']):
            raise ValueError(f'来源没有完整 SHA/hash：{p["id"]}')
        if p.get('source_kind') == 'git-files':
            if not p.get('files'):
                raise ValueError('固定 Git 文件清单为空')
            digest = hashlib.sha256(json.dumps(p['files'], sort_keys=True, separators=(',', ':')).encode()).hexdigest()
            if digest != p['source_manifest_sha256']:
                raise ValueError('Git 文件清单 hash 不匹配')
            paths = set()
            for f in p['files']:
                safe_path(f['path']); https_url(f['url'])
                if f['path'].casefold() in paths or not re.fullmatch('[a-f0-9]{64}', f['sha256']):
                    raise ValueError('文件清单路径重复或 hash 缺失')
                paths.add(f['path'].casefold())
        else:
            https_url(p['archive_url'])
            if not re.fullmatch('[a-f0-9]{64}', p['archive_sha256']):
                raise ValueError('归档 hash 缺失')
        directory = str(safe_path(p['source_subdir']))
        if directory.casefold() in directories or '/' in directory:
            raise ValueError('来源目录重复或嵌套')
        directories.add(directory.casefold())
        for name in [*p['required_files'], *p['license_files']]:
            safe_path(name)
        if not p['license_files'] or p['license'] == 'NOASSERTION':
            raise ValueError(f'没有已核对许可：{p["id"]}')
        for patch in p['patch_series']:
            safe_path(patch['path'])
            if not re.fullmatch('[a-f0-9]{64}', patch['sha256']):
                raise ValueError('补丁未锁定哈希')
        packages[p['id']] = p
    def visit(id, chain=()):
        if id in chain:
            raise ValueError('gitlink 环')
        p = packages[id]
        paths = set()
        for g in p['gitlinks']:
            safe_path(g['path'])
            if g['path'] in paths:
                raise ValueError('gitlink 重复')
            paths.add(g['path'])
            if 'package' in g:
                child = packages[g['package']]
                if child['revision'] != g['revision']:
                    raise ValueError(f'gitlink 版本不一致：{id}/{g["path"]}')
                visit(child['id'], (*chain, id))
            elif g.get('bundled'):
                if p.get('source_kind') != 'release-archive' or not re.fullmatch('[a-f0-9]{40}', g['revision']):
                    raise ValueError('内含gitlink必须来自固定官方完整源码归档')
            elif not g.get('excluded_reason'):
                raise ValueError('未处理的 gitlink')
    for id in packages:
        visit(id)
    integration_paths = set()
    for record in data.get('integration_files', []):
        relative = str(safe_path(record['path']))
        if relative in integration_paths:
            raise ValueError(f'集成文件路径重复：{relative}')
        integration_paths.add(relative)
        if relative in GPL_PATCH_BINDINGS:
            _validate_patch_binding(record, packages, data)
        if sha256(REPO / relative) != record['sha256']:
            raise ValueError(f'集成文件与来源锁不一致：{relative}')
    missing_patches = set(GPL_PATCH_BINDINGS) - integration_paths
    if missing_patches:
        raise ValueError(f'GPL 来源补丁未绑定来源锁：{sorted(missing_patches)}')
    data['_sha256'] = sha256(path)
    return data


def dump(path, value):
    Path(path).parent.mkdir(parents=True, exist_ok=True)
    Path(path).write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8', newline='\n')
