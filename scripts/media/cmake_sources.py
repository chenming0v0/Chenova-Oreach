# SPDX-License-Identifier: AGPL-3.0-only
"""把固定上游 CPM 声明重定向到已验证本地树，保留 download-only 语义。"""
from pathlib import Path
import re
from archive_io import sha256
from source_lock import dump

DOWNLOAD_ONLY = {'build-deps', 'sunshine-common-c', 'nvapi', 'vigemclient',
                 'nv-codec-11', 'nv-codec-12', 'nv-codec-13', 'nv-codec-13-1'}


def prepare_cpm(lock, source_root, logs):
    selected = {p['cpm_name']: p for p in lock['packages'] if p.get('cpm_name') and p['id'] != 'sunshine'}
    seen, changes = set(), []
    for component in ['sunshine', 'build-deps']:
        path = source_root / component / 'package-lock.cmake'
        before = sha256(path)
        text = path.read_text(encoding='utf-8')
        def replace(match):
            name = match.group(1)
            if name not in selected:
                return match.group(0)
            if name in seen:
                raise ValueError(f'CPM 依赖声明重复：{name}')
            seen.add(name)
            p = selected[name]
            local = (source_root / p['source_subdir']).as_posix()
            if any(c in local for c in ['"', ';', '\n']):
                raise ValueError('CMake 源码路径包含特殊字符')
            mode = '\n        DOWNLOAD_ONLY YES' if p['id'] in DOWNLOAD_ONLY else ''
            return f'CPMDeclarePackage({name}\n        NAME {name}\n        SOURCE_DIR "{local}"{mode}\n)'
        changed = re.sub(r'^CPMDeclarePackage\(([^\s)]+).*?^\)', replace, text, flags=re.M | re.S)
        path.write_text(changed, encoding='utf-8', newline='\n')
        saved = logs / (component + '-package-lock.cmake')
        saved.write_text(changed, encoding='utf-8', newline='\n')
        changes.append({'component': component, 'before_sha256': before, 'after_sha256': sha256(path)})
    if seen != set(selected):
        raise ValueError(f'缺少固定 CPM 声明：{set(selected) - seen}')
    dump(logs / 'cpm-local-sources.json', {'changes': changes, 'packages': sorted(seen)})
    return changes
