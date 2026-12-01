# SPDX-License-Identifier: AGPL-3.0-only
"""按固定锁生成完整源码树；--verify/--locked 均禁止接受变化的缓存。"""
import argparse
import hashlib
import configparser
import http.client
import json
import os
from pathlib import Path
import shutil
import socket
import ssl
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
from archive_io import HTTPSRedirect, https_url, extract_tar, inventory, verify_inventory, sha256
from patches import apply_patch
from source_lock import DEFAULT_LOCK, REPO, dump, load_lock

DOWNLOAD_ATTEMPTS = 5


def _retryable_download_error(error):
    if isinstance(error, urllib.error.HTTPError):
        return error.code in (429, 500, 502, 503, 504)
    reason = error.reason if isinstance(error, urllib.error.URLError) else error
    return (isinstance(reason, (TimeoutError, ConnectionError, http.client.IncompleteRead, ssl.SSLEOFError))
            or isinstance(reason, socket.gaierror) and reason.errno == socket.EAI_AGAIN)


def download_source(url, destination, expected, component, max_bytes=4 * 1024**3):
    """固定来源仅重试瞬时传输失败；完整校验后原子发布缓存。"""
    https_url(url)
    destination = Path(destination)
    if destination.exists():
        actual = sha256(destination)
        if actual != expected:
            raise ValueError(f'缓存哈希不匹配：component={component}')
        return actual
    destination.parent.mkdir(parents=True, exist_ok=True)
    opener = urllib.request.build_opener(HTTPSRedirect())
    for attempt in range(1, DOWNLOAD_ATTEMPTS + 1):
        context = f'component={component} attempt={attempt}/{DOWNLOAD_ATTEMPTS}'
        fd, tmp = tempfile.mkstemp(prefix='.download-', dir=destination.parent)
        try:
            with os.fdopen(fd, 'wb') as out:
                request = urllib.request.Request(url, headers={'User-Agent': 'Oreach-media-source/1'})
                with opener.open(request, timeout=180) as response:
                    length = response.getheader('Content-Length')
                    length = int(length) if length is not None else None
                    total = 0
                    while chunk := response.read(1024**2):
                        total += len(chunk)
                        if total > max_bytes:
                            raise ValueError(f'下载超过限制：{context}')
                        out.write(chunk)
                    # 定长响应的 read(size) 遇到提前 EOF 不一定抛异常。
                    if length is not None and total < length:
                        raise http.client.IncompleteRead(b'', length - total)
            actual = sha256(tmp)
            if actual != expected:
                raise ValueError(f'SHA256 不匹配：{context}')
            os.replace(tmp, destination)
            print(f'来源下载已校验：{context}', file=sys.stderr)
            return actual
        except (OSError, http.client.HTTPException) as error:
            retry = _retryable_download_error(error) and attempt < DOWNLOAD_ATTEMPTS
            if isinstance(error, urllib.error.HTTPError):
                reason = f'HTTP {error.code}'
                error.close()
            else:
                reason = type(error.reason if isinstance(error, urllib.error.URLError) else error).__name__
            message = f'来源下载失败：{context} reason={reason}'
            if not retry:
                raise RuntimeError(message) from None
            print(f'{message}，{2 ** attempt} 秒后重试', file=sys.stderr)
        finally:
            Path(tmp).unlink(missing_ok=True)
        time.sleep(2 ** attempt)


def verify_tree(lock, output):
    ledger = json.loads((output / 'source-ledger.json').read_text(encoding='utf-8'))
    if ledger['lock_sha256'] != lock['_sha256']:
        raise ValueError('来源账本与锁文件不一致')
    verify_inventory(output / 'sources', ledger['files'])
    if 'prepared_files' in ledger:
        verify_inventory(output / 'prepared', ledger['prepared_files'])
    return ledger


def fetch(lock_path, output, cache=None):
    lock = load_lock(lock_path)
    output = Path(output).resolve()
    if output.exists():
        return verify_tree(lock, output)
    cache = Path(cache) if cache else output.parent / 'media-download-cache'
    output.parent.mkdir(parents=True, exist_ok=True)
    staging = Path(tempfile.mkdtemp(prefix='.media-fetch-', dir=output.parent))
    packages = {p['id']: p for p in lock['packages']}
    sources = staging / 'sources'
    completed = set()
    try:
        for p in lock['packages']:
            dest = sources / p['source_subdir']
            if p.get('source_kind') == 'git-files':
                for f in p['files']:
                    cached = cache / p['id'] / f['path']
                    download_source(f['url'], cached, f['sha256'], f'{p["id"]}/{f["path"]}')
                    content = cached.read_bytes()
                    blob = hashlib.sha1(b'blob ' + str(len(content)).encode() + b'\0' + content).hexdigest()
                    if blob != f['git_blob_sha1']:
                        raise ValueError(f'Git blob 不匹配：{f["path"]}')
                    target = dest / f['path']; target.parent.mkdir(parents=True, exist_ok=True)
                    shutil.copy2(cached, target)
            else:
                archive = cache / (p['id'] + '.tar.gz')
                download_source(p['archive_url'], archive, p['archive_sha256'], p['id'])
                extract_tar(archive, dest, exclude=lock.get('distribution_excludes', {}).get(p['id'], []))
            gitmodules = dest / '.gitmodules'
            if gitmodules.is_file():
                config = configparser.ConfigParser()
                config.read(gitmodules, encoding='utf-8')
                actual = {config[s]['path']: urllib.parse.urljoin(p['repository'].rstrip('/') + '/', config[s]['url']).removesuffix('.git') for s in config.sections()}
                recorded = {g['path']: g['repository'].removesuffix('.git') for g in p['gitlinks']}
                if actual != recorded:
                    raise ValueError(f'gitmodules 与锁不符：{p["id"]}')
            elif p['gitlinks'] and not p.get('gitmodules_export_ignored'):
                raise ValueError(f'缺少 gitmodules：{p["id"]}')
            if p.get('gitmodules_export_ignored') and any('package' in g for g in p['gitlinks']):
                raise ValueError('导出忽略 gitmodules 的来源必须显式排除所有未消费的子模块')
            for link in p['gitlinks']:
                if link.get('bundled') and not any((dest / link['path']).rglob('*')):
                    raise ValueError(f'官方完整归档缺少内含gitlink实体：{p["id"]}/{link["path"]}')
            for name in [*p['required_files'], *p['license_files']]:
                if not (dest / name).is_file() or not (dest / name).stat().st_size:
                    raise ValueError(f'来源必需文件缺失：{p["id"]}/{name}')
        def assemble(id):
            if id in completed:
                return
            p = packages[id]
            dest = sources / p['source_subdir']
            for g in p['gitlinks']:
                if 'package' not in g:
                    continue
                assemble(g['package'])
                target = dest / g['path']
                if target.exists():
                    if any(target.iterdir()):
                        raise ValueError(f'gitlink 非空：{target}')
                    target.rmdir()
                shutil.copytree(sources / packages[g['package']]['source_subdir'], target)
            if id == 'sunshine' and lock.get('android_host'):
                # Android基线必须在Windows受控host补丁之前保存，避免修改同一nvhttp.cpp。
                base = staging / 'prepared/sunshine-android-base'
                base.mkdir(parents=True)
                for name in ('src', 'third-party'):
                    shutil.copytree(dest / name, base / name)
                shutil.copy2(dest / 'LICENSE', base / 'LICENSE')
            for patch in p['patch_series']:
                if patch.get('application') == 'controlled-host':
                    from integrated_sources import apply_host
                    if sha256(REPO / patch['path']) != patch['sha256']:
                        raise ValueError('受控 host 补丁 hash 不匹配')
                    apply_host(dest)
                else:
                    apply_patch(dest, REPO / patch['path'], patch['sha256'])
            completed.add(id)
        for id in packages:
            assemble(id)
        ledger = {'schema': 1, 'lock_sha256': lock['_sha256'], 'packages': lock['packages'],
                  'distribution_excludes': lock.get('distribution_excludes', {}), 'files': inventory(sources)}
        if lock.get('integration_files'):
            from integrated_sources import prepare_protocol
            prepare_protocol(lock, sources, staging / 'prepared/protocol')
            if lock.get('android_host'):
                import subprocess
                import sys
                subprocess.run([sys.executable, '-B', str(REPO / 'engine/host/android/stage_upstream.py'),
                                '--source', str(staging / 'prepared/sunshine-android-base'),
                                '--output', str(staging / 'prepared/sunshine-android'),
                                '--patches', str(REPO / 'third_party/media/patches/sunshine-android')], check=True)
            ledger['prepared_files'] = inventory(staging / 'prepared')
            ledger['integration_files'] = lock['integration_files']
        dump(staging / 'source-ledger.json', ledger)
        shutil.copy2(lock_path, staging / 'upstreams.lock.json')
        staging.rename(output)
        return ledger
    finally:
        if staging.exists():
            shutil.rmtree(staging)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--lock', type=Path, default=DEFAULT_LOCK)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--cache', type=Path)
    parser.add_argument('--verify', action='store_true')
    parser.add_argument('--locked', action='store_true')
    args = parser.parse_args()
    ledger = fetch(args.lock, args.output, args.cache)
    print(f'来源校验完成：{len(ledger["packages"])} 个固定来源，{len(ledger["files"])} 个文件')


if __name__ == '__main__':
    main()
