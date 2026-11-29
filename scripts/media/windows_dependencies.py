# SPDX-License-Identifier: AGPL-3.0-only
"""云端收集 UCRT64 实际安装包、对应完整源码与许可证，支持审核后的锁重放。"""
import argparse
import json
from pathlib import Path
import re
import subprocess
from archive_io import download
from provenance import build_info, require_cloud_windows
from msys_tools import native_path, verification_keyring, verify_signature
from source_lock import DEFAULT_LOCK, dump, load_lock
from windows_licenses import collect_licenses, open_tar


def run(*args):
    return subprocess.check_output(args, text=True, encoding='utf-8').strip()


def native(path):
    return native_path(path)


def read_desc(path):
    text = path.read_text(encoding='utf-8')
    return {name: value.strip().splitlines() for name, value in re.findall(r'%([A-Z0-9]+)%\n(.*?)(?=\n%|\Z)', text, re.S)}


def first_value(description, key, default):
    # pacman 的空字段解析为 []；默认值只用于元数据，不替代来源或许可实体。
    return next((value for value in description.get(key, []) if value.strip()), default)


def validate_source_archive(path):
    # 源码包包含 PKGBUILD 和上游实体，只有下载地址的配方包不能通过。
    with open_tar(path) as tar:
        names = [m.name for m in tar if m.isfile()]
    if not any(n.endswith('/PKGBUILD') for n in names):
        raise ValueError(f'缺少 PKGBUILD：{path}')
    if not any(n.endswith(('.tar.gz', '.tar.xz', '.tar.bz2', '.tar.zst', '.zip', '.tgz', '.c', '.h', '.cpp', '.py')) or '/.git/objects/' in n for n in names):
        raise ValueError(f'源码包没有上游源码实体：{path}')


def prepare(output, locked=None, lock_path=DEFAULT_LOCK):
    require_cloud_windows()
    if output.exists():
        raise ValueError('依赖归档目录必须不存在')
    output.mkdir(parents=True)
    with verification_keyring(output / 'signature-logs') as keyring:
        return prepare_packages(output, locked, lock_path, keyring)


def prepare_packages(output, locked, lock_path, keyring):
    old = json.loads(locked.read_text(encoding='utf-8')) if locked else None
    if old and old['upstream_lock_sha256'] != load_lock(lock_path)['_sha256']:
        raise ValueError('expanded lock 与上游锁不一致')
    if old:
        binaries = []
        for p in old['packages']:
            target = output / 'binary' / p['binary']['filename']
            download(p['binary']['url'], target, p['binary']['sha256'])
            signature = target.with_suffix(target.suffix + '.sig')
            download(p['binary']['url'] + '.sig', signature, p['binary'].get('signature_sha256'))
            verify_signature(signature, target, output / 'signature-logs', keyring=keyring)
            binaries.append(str(target))
        subprocess.run(['pacman', '-U', '--noconfirm', *binaries], check=True)
    db = native('/var/lib/pacman/local')
    packages = []
    for desc in sorted(db.glob('*/desc')):
        d = read_desc(desc)
        name = d['NAME'][0]
        if not name.startswith('mingw-w64-ucrt-x86_64-'):
            continue
        version = d['VERSION'][0]
        base = first_value(d, 'BASE', name.replace('ucrt-x86_64-', ''))
        info = {'name': name, 'version': version, 'base': base, 'license': d.get('LICENSE') or ['NOASSERTION'],
                'homepage': first_value(d, 'URL', 'NOASSERTION')}
        previous = next((p for p in old['packages'] if p['name'] == name), None) if old else None
        if previous:
            if previous['version'] != version:
                raise ValueError(f'安装版本与锁不一致：{name}')
            info['binary'] = dict(previous['binary'])
            info['source'] = dict(previous['source'])
        else:
            urls = run('pacman', '-Sp', '--print-format', '%n|%v|%l', '--nodeps', name).splitlines()
            match = [line.split('|', 2) for line in urls if line.startswith(name + '|')]
            if len(match) != 1 or match[0][1] != version:
                raise ValueError(f'已安装包与仓库版本不符，请更新云端 runner：{name} {version}')
            url = match[0][2]
            info['binary'] = {'url': url, 'filename': url.rsplit('/', 1)[1]}
            source = f'{base}-{version.split(":")[-1]}.src.tar.zst'
            info['source'] = {'url': f'https://repo.msys2.org/mingw/sources/{source}', 'filename': source}
        packages.append(info)
    if not packages:
        raise ValueError('没有 UCRT64 实际依赖')
    if old and [(p['name'], p['version']) for p in packages] != [(p['name'], p['version']) for p in old['packages']]:
        raise ValueError('UCRT64 安装集合与 expanded lock 不符')
    dump(output / 'observed-packages.json', {'status': 'awaiting-source-signature-license-verification', 'packages': packages})
    old_by_name = {p['name']: p for p in old['packages']} if old else {}
    # split package 共享同一个源码，按实体去重并顺序处理签名。
    sources = {}
    for p in packages:
        expected = old_by_name.get(p['name'], {})
        b = p['binary']; dest = output / 'binary' / b['filename']
        b['sha256'] = download(b['url'], dest, expected.get('binary', {}).get('sha256'))
        sig = dest.with_suffix(dest.suffix + '.sig')
        download(b['url'] + '.sig', sig, expected.get('binary', {}).get('signature_sha256'))
        b['signature_sha256'] = verify_signature(sig, dest, output / 'signature-logs', keyring=keyring)
        s = p['source']
        if s['filename'] not in sources:
            src = output / 'source' / s['filename']
            digest = download(s['url'], src, expected.get('source', {}).get('sha256'))
            sig = src.with_suffix(src.suffix + '.sig')
            download(s['url'] + '.sig', sig, expected.get('source', {}).get('signature_sha256'))
            signature_digest = verify_signature(sig, src, output / 'signature-logs', keyring=keyring)
            validate_source_archive(src)
            sources[s['filename']] = (digest, signature_digest)
        s['sha256'], s['signature_sha256'] = sources[s['filename']]
        print('已验签归档', p['name'], p['version'], flush=True)
    collect_licenses(output, packages, old_by_name)
    lock = load_lock(lock_path)
    expanded = {'schema': 1, 'mode': 'locked' if old else 'bootstrap-review-required',
                'upstream_lock_sha256': lock['_sha256'], 'packages': packages,
                'tool_inventory': run('pacman', '-Q'), 'BUILD-INFO': build_info(lock, 'windows-dependencies')}
    dump(output / 'expanded-lock.json', expanded)
    dump(output / 'BUILD-INFO.json', expanded['BUILD-INFO'])
    return expanded


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--locked', type=Path)
    args = parser.parse_args()
    prepare(args.output, args.locked)
