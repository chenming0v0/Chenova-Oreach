# SPDX-License-Identifier: AGPL-3.0-only
"""只在校验完成后发布下载物；解包不信任归档路径和链接。"""
import hashlib
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import tarfile
import tempfile
import time
import urllib.parse
import urllib.request
import zipfile


def sha256(path):
    with Path(path).open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def safe_path(name):
    if '\\' in name or ':' in name or name.startswith('/'):
        raise ValueError(f'不安全的路径：{name}')
    parts = name.rstrip('/').split('/')
    if not parts or any(p in ('', '.', '..') for p in parts):
        raise ValueError(f'不安全的路径：{name}')
    for p in parts:
        if p.endswith((' ', '.')) or re.fullmatch(r'(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\..*)?', p, re.I):
            raise ValueError(f'Windows 不可移植的路径：{name}')
    return PurePosixPath(*parts)


def https_url(url):
    u = urllib.parse.urlsplit(url)
    if u.scheme != 'https' or not u.hostname or u.username or u.password:
        raise ValueError(f'只接受无凭据 HTTPS URL：{url}')
    return url


class HTTPSRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        https_url(newurl)
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def download(url, destination, expected=None, max_bytes=4 * 1024**3):
    https_url(url)
    destination = Path(destination)
    if destination.exists():
        actual = sha256(destination)
        if expected and actual != expected:
            raise ValueError(f'缓存哈希不匹配：{destination}')
        return actual
    destination.parent.mkdir(parents=True, exist_ok=True)
    opener = urllib.request.build_opener(HTTPSRedirect())
    for attempt in range(3):
        fd, tmp = tempfile.mkstemp(prefix='.download-', dir=destination.parent)
        try:
            with os.fdopen(fd, 'wb') as out:
                with opener.open(urllib.request.Request(url, headers={'User-Agent': 'Oreach-media-source/1'}), timeout=180) as response:
                    total = 0
                    while chunk := response.read(1024**2):
                        total += len(chunk)
                        if total > max_bytes:
                            raise ValueError(f'下载超过限制：{url}')
                        out.write(chunk)
            actual = sha256(tmp)
            if expected and actual != expected:
                raise ValueError(f'SHA256 不匹配：{url}: {actual}')
            os.replace(tmp, destination)
            return actual
        except (OSError, urllib.error.URLError):
            if attempt == 2:
                raise
            time.sleep(attempt + 1)
        finally:
            Path(tmp).unlink(missing_ok=True)


def _link_target(name, target, hard):
    if '\\' in target or ':' in target or target.startswith('/'):
        raise ValueError(f'归档链接越界：{name} -> {target}')
    parts = [] if hard else list(PurePosixPath(name).parent.parts)
    for part in target.split('/'):
        if part in ('', '.'):
            continue
        if part == '..':
            if not parts:
                raise ValueError(f'归档链接越界：{name} -> {target}')
            parts.pop()
        else:
            parts.append(part)
    return str(safe_path('/'.join(parts)))


def extract_tar(archive, destination, strip_root=True, exclude=()):
    """拒绝特殊文件/大小写碰撞；内部文件链接转为普通文件，适配 Windows。"""
    destination = Path(destination)
    if destination.exists():
        raise ValueError(f'解包目录必须不存在：{destination}')
    with tarfile.open(archive, 'r:*') as tar:
        members = tar.getmembers()
        if len(members) > 300000 or sum(m.size for m in members) > 12 * 1024**3:
            raise ValueError('归档展开大小超过限制')
        mapping, folded = {}, {}
        roots = set()
        for m in members:
            name = str(safe_path(m.name))
            roots.add(name.split('/')[0])
            if name in mapping or name.casefold() in folded:
                raise ValueError(f'重复或大小写碰撞路径：{name}')
            if not (m.isdir() or m.isfile() or m.issym() or m.islnk()):
                raise ValueError(f'特殊文件被拒绝：{name}')
            mapping[name] = m
            folded[name.casefold()] = name
        if strip_root and len(roots) != 1:
            raise ValueError('归档必须只有一个顶层目录')
        for name in mapping:
            for parent in PurePosixPath(name).parents:
                key = str(parent)
                if key in mapping and not mapping[key].isdir():
                    raise ValueError(f'归档父目录不是目录：{key}')
        def relative(name):
            return '/'.join(name.split('/')[1:]) if strip_root else name
        def omitted(name):
            rel = relative(name)
            return any(rel == x or rel.startswith(x + '/') for x in exclude)
        def resolve_file(name, seen=()):
            if name in seen or name not in mapping or omitted(name):
                raise ValueError(f'循环、缺失或排除的链接目标：{name}')
            m = mapping[name]
            if m.isfile() or m.isdir():
                return m
            if m.issym() or m.islnk():
                target = _link_target(name, m.linkname, m.islnk())
                if strip_root and target.split('/')[0] not in roots:
                    raise ValueError(f'链接逃离源码根：{name}')
                return resolve_file(target, (*seen, name))
            raise ValueError(f'不支持的链接目标：{name}')
        # 先验证所有链接，确保失败前不会写入输出目录。
        for name, m in mapping.items():
            if not omitted(name) and (m.issym() or m.islnk()):
                resolve_file(name)
        destination.parent.mkdir(parents=True, exist_ok=True)
        staging = Path(tempfile.mkdtemp(prefix='.extract-', dir=destination.parent))
        try:
            def materialize(name, target, ancestors=()):
                if name in ancestors:
                    raise ValueError(f'目录链接形成循环：{name}')
                resolved = resolve_file(name)
                if resolved.isdir():
                    target.mkdir(parents=True, exist_ok=True)
                    prefix = str(safe_path(resolved.name)) + '/'
                    for child in mapping:
                        if child.startswith(prefix) and '/' not in child[len(prefix):] and not omitted(child):
                            materialize(child, target / child[len(prefix):], (*ancestors, name))
                else:
                    target.parent.mkdir(parents=True, exist_ok=True)
                    with tar.extractfile(resolved) as src, target.open('xb') as out:
                        shutil.copyfileobj(src, out)
                    target.chmod(0o755 if resolved.mode & 0o111 else 0o644)
            # 普通条目先落盘；目录链接稍后独立复制，既保留内容又不要求 Windows 创建链接。
            for name, m in mapping.items():
                rel = relative(name)
                if not rel or omitted(name):
                    continue
                target = staging / rel
                if m.isdir():
                    target.mkdir(parents=True, exist_ok=True)
                elif m.isfile():
                    materialize(name, target)
            for name, m in mapping.items():
                rel = relative(name)
                if rel and not omitted(name) and (m.issym() or m.islnk()):
                    materialize(name, staging / rel)
            staging.rename(destination)
        finally:
            if staging.exists():
                shutil.rmtree(staging)


def inventory(root):
    result = []
    for p in sorted(Path(root).rglob('*')):
        if p.is_symlink():
            raise ValueError(f'快照禁止未展开链接：{p}')
        if p.is_file():
            result.append({'path': p.relative_to(root).as_posix(), 'sha256': sha256(p), 'size': p.stat().st_size})
    return result


def verify_inventory(root, records):
    actual = inventory(root)
    if actual != records:
        expected = {x['path']: x['sha256'] for x in records}
        found = {x['path']: x['sha256'] for x in actual}
        changed = [k for k in set(expected) | set(found) if expected.get(k) != found.get(k)]
        raise ValueError(f'源码快照发生变化：{changed[:12]}')


def zip_tree(root, output):
    root, output = Path(root), Path(output)
    if output.resolve().is_relative_to(root.resolve()):
        raise ValueError('归档输出不能在输入目录内')
    records = inventory(root)
    if not records:
        raise ValueError('不能归档空目录')
    with zipfile.ZipFile(output, 'x', compression=zipfile.ZIP_DEFLATED, compresslevel=6) as z:
        for item in records:
            z.write(root / item['path'], item['path'])
    return records
