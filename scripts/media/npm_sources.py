# SPDX-License-Identifier: AGPL-3.0-only
"""按 Sunshine package-lock.json 的 SRI 保存 Web UI 依赖实体，不执行包脚本。"""
import argparse
import base64
import concurrent.futures
import hashlib
import json
from pathlib import Path
import re
import shutil
import tarfile
from archive_io import download, sha256
from source_lock import DEFAULT_LOCK, REPO, dump, load_lock


def collect(source, output, source_root=None, lock_path=DEFAULT_LOCK):
    upstream_lock = load_lock(lock_path)
    packages = {p["id"]: p for p in upstream_lock["packages"]}
    source_root = source_root or source.parent
    package_lock = source / 'package-lock.json'
    lock = json.loads(package_lock.read_text(encoding='utf-8'))
    output.mkdir(parents=True, exist_ok=False)
    def one(pair):
        name, p = pair
        if not name:
            return None
        url, integrity = p.get('resolved'), p.get('integrity')
        if not url or not integrity:
            raise ValueError(f'npm 依赖没有固定归档/SRI：{name}')
        token = next((s for s in integrity.split() if s.startswith('sha512-')), None)
        if not token:
            raise ValueError(f'npm 依赖缺少 SHA512：{name}')
        identity = hashlib.sha256((name + url).encode()).hexdigest()
        dest = output / 'archives' / (identity + '.tgz')
        download(url, dest)
        with dest.open('rb') as stream:
            digest = base64.b64encode(hashlib.file_digest(stream, 'sha512').digest()).decode()
        if digest != token.split('-', 1)[1]:
            raise ValueError(f'npm SRI 不匹配：{name}')
        notices = []
        with tarfile.open(dest) as tar:
            members = [m for m in tar if m.isfile() and re.search(r'(^|/)(LICEN[CS]E[^/]*|COPYING[^/]*|NOTICE[^/]*)$', m.name, re.I)]
            for i, m in enumerate(members):
                file = output / 'licenses' / identity / f'{i}-{Path(m.name).name}'
                file.parent.mkdir(parents=True, exist_ok=True)
                if m.size > 8 * 1024**2:
                    raise ValueError('npm 许可文件大小异常')
                file.write_bytes(tar.extractfile(m).read())
                notices.append({'path': file.relative_to(output).as_posix(), 'sha256': sha256(file)})
        license_source = None
        if not notices:
            supplement = json.loads((REPO / 'licenses/media/npm-supplement/index.json').read_text(encoding='utf-8'))
            for rule in supplement:
                if name.split('node_modules/')[-1] == rule['name'] and p['version'] == rule['version']:
                    for i, entry in enumerate(rule['license_files']):
                        src = REPO / entry['path']
                        if sha256(src) != entry['sha256']:
                            raise ValueError('npm 补充许可证 hash 不匹配')
                        file = output / 'licenses' / identity / f'supplement-{i}-{src.name}'
                        file.parent.mkdir(parents=True, exist_ok=True); shutil.copy2(src, file)
                        notices.append({'path': file.relative_to(output).as_posix(), 'sha256': sha256(file)})
                    license_source = {'repository': rule['repository'], 'revision': rule['revision']}
                    break
        if not notices:
            package_name = name.split('node_modules/')[-1]
            for rule in upstream_lock.get('npm_license_sources', []):
                if rule['version'] != p['version']:
                    continue
                if package_name != rule.get('name') and not (rule.get('name_prefix') and package_name.startswith(rule['name_prefix'])):
                    continue
                origin = packages[rule['package']]
                for i, rel in enumerate(origin['license_files']):
                    src = source_root / origin['source_subdir'] / rel
                    file = output / 'licenses' / identity / f'upstream-{i}-{Path(rel).name}'
                    file.parent.mkdir(parents=True, exist_ok=True); shutil.copy2(src, file)
                    notices.append({'path': file.relative_to(output).as_posix(), 'sha256': sha256(file)})
                license_source = {'package': origin['id'], 'revision': origin['revision'], 'url': origin['repository']}
                break
        return {'name': name, 'version': p['version'], 'url': url, 'integrity': integrity,
                'sha256': sha256(dest), 'archive': dest.relative_to(output).as_posix(),
                'license_source': license_source, 'license_declared': p.get('license', 'NOASSERTION'), 'license_files': notices,
                'license_review': 'text-present' if notices else 'build-tool-not-redistributed', 'dev': p.get('dev', False)}
    with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
        records = [r for r in pool.map(one, lock['packages'].items()) if r]
    # 上游未附正文的纯开发工具只用于 CI 缓存，二进制/源码资产不重新分发该包。
    for record in records:
        record['redistribute'] = bool(record['license_files'])
    dump(output / 'expanded-lock.json', {'schema': 1, 'package_lock_sha256': sha256(package_lock), 'packages': records})
    unresolved = [r['name'] for r in records if not r['license_files'] and not r['dev']]
    if unresolved:
        raise ValueError(f'发行 Web UI 依赖缺少许可正文：{unresolved}')
    return records


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--source', required=True, type=Path)
    p.add_argument('--output', required=True, type=Path)
    p.add_argument('--lock', type=Path, default=DEFAULT_LOCK)
    a = p.parse_args()
    collect(a.source, a.output, lock_path=a.lock)
