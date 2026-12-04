# SPDX-License-Identifier: AGPL-3.0-only
"""云端收集 UCRT64 实际安装包、对应完整源码与许可证，支持审核后的锁重放。"""
import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
from urllib.parse import unquote, urlsplit
from archive_io import download
from provenance import build_info, require_cloud_windows
from msys_tools import native_path, verification_keyring, verify_signature
from source_lock import DEFAULT_LOCK, dump, load_lock
from windows_licenses import collect_licenses, member_path, open_tar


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


def _pack_digest(stream, size, algorithm):
    digest_size = hashlib.new(algorithm).digest_size
    if size < 12 + digest_size:
        raise ValueError('Git pack 长度不足')
    header = stream.read(12)
    if len(header) != 12 or header[:4] != b'PACK' or int.from_bytes(header[4:8], 'big') not in (2, 3):
        raise ValueError('Git pack 头或版本无效')
    object_count = int.from_bytes(header[8:12], 'big')
    if object_count < 1:
        raise ValueError('Git pack 没有对象')
    digest = hashlib.new(algorithm); digest.update(header)
    remaining = size - len(header); tail = b''
    while remaining:
        chunk = stream.read(min(1024 * 1024, remaining))
        if not chunk: raise ValueError('Git pack 被截断')
        remaining -= len(chunk)
        data = tail + chunk
        if len(data) > digest_size:
            digest.update(data[:-digest_size]); tail = data[-digest_size:]
        else:
            tail = data
    if len(tail) != digest_size or digest.digest() != tail:
        raise ValueError('Git pack 校验和不匹配')
    return {'count': object_count, 'checksum': tail}


def _valid_pack_index(data, pack, head_oid, algorithm):
    digest_size = hashlib.new(algorithm).digest_size
    if len(data) < 8 + 256 * 4 or data[:4] != b'\xfftOc' or int.from_bytes(data[4:8], 'big') != 2:
        return False
    count = int.from_bytes(data[8 + 255 * 4:12 + 255 * 4], 'big')
    if count != pack['count'] or count < 1:
        return False
    oid_start = 8 + 256 * 4
    oid_end = oid_start + count * digest_size
    crc_end = oid_end + count * 4
    offset_end = crc_end + count * 4
    if offset_end > len(data): return False
    offsets = [int.from_bytes(data[crc_end + i * 4:crc_end + (i + 1) * 4], 'big') for i in range(count)]
    large_count = sum(bool(offset & 0x80000000) for offset in offsets)
    checksum_start = offset_end + large_count * 8
    if len(data) != checksum_start + 2 * digest_size: return False
    pack_checksum = data[checksum_start:checksum_start + digest_size]
    index_checksum = data[checksum_start + digest_size:]
    return (pack_checksum == pack['checksum'] and
            hashlib.new(algorithm, data[:-digest_size]).digest() == index_checksum and
            head_oid in (data[offset:offset + digest_size] for offset in range(oid_start, oid_end, digest_size)))


def _valid_git_mirror(root, records):
    config = records.get(root + '/config')
    head = records.get(root + '/HEAD')
    packed_refs = records.get(root + '/packed-refs')
    if not config or not head or not packed_refs:
        return False
    config_text = config.decode('utf-8', errors='strict')
    object_format = re.search(r'(?im)^\s*objectformat\s*=\s*(sha1|sha256)\s*$', config_text)
    algorithm = object_format.group(1).lower() if object_format else 'sha1'
    size = hashlib.new(algorithm).digest_size
    head_text = head.decode('ascii', errors='strict').strip()
    if head_text.startswith('ref: '):
        ref_name = head_text[5:]
        refs = {}
        for line in packed_refs.decode('ascii', errors='strict').splitlines():
            fields = line.split()
            if len(fields) == 2 and re.fullmatch(r'[0-9a-fA-F]{%d}' % (size * 2), fields[0]):
                refs[fields[1]] = bytes.fromhex(fields[0])
        prefix = root + '/'
        for name, value in records.items():
            if name.startswith(prefix + 'refs/'):
                oid = re.fullmatch(r'[0-9a-fA-F]{%d}' % (size * 2), value.decode('ascii', errors='ignore').strip())
                if oid: refs[name[len(prefix):]] = bytes.fromhex(oid.group(0))
        head_oid = refs.get(ref_name)
    else:
        match = re.fullmatch(r'[0-9a-fA-F]{%d}' % (size * 2), head_text)
        head_oid = bytes.fromhex(match.group(0)) if match else None
    if head_oid is None: return False
    packs = {}
    indexes = {}
    for name, record in records.items():
        parts = name.split('/')
        if len(parts) < 4 or parts[-3:-1] != ['objects', 'pack']:
            continue
        root_name = '/'.join(parts[:-3])
        if root_name != root: continue
        if parts[-1].endswith('.pack'):
            packs[parts[-1][:-5]] = record
        elif parts[-1].endswith('.idx'):
            indexes[parts[-1][:-4]] = record
    for stem, pack in packs.items():
        index = indexes.get(stem)
        if index and _valid_pack_index(index['data'], pack, head_oid, algorithm):
            return True
    return False


def _sha256_stream(stream):
    digest = hashlib.sha256()
    while chunk := stream.read(1024 * 1024):
        digest.update(chunk)
    return digest.hexdigest()


def _shell_array(text, name):
    match = re.search(r'(?m)^\s*' + re.escape(name) + r'\s*=\s*\(', text)
    if not match:
        raise ValueError(f'PKGBUILD 缺少 {name}=()')
    opening = text.find('(', match.start(), match.end())
    depth = 1
    quote = None
    escaped = False
    comment = False
    index = opening + 1
    while index < len(text):
        char = text[index]
        if comment:
            if char == '\n':
                comment = False
        elif escaped:
            escaped = False
        elif char == '\\' and quote != "'":
            escaped = True
        elif quote:
            if char == quote:
                quote = None
        elif char in "'\"":
            quote = char
        elif char == '#':
            comment = True
        elif char == '(':
            depth += 1
        elif char == ')':
            depth -= 1
            if depth == 0:
                import shlex
                body = text[opening + 1:index].replace('\\\n', ' ')
                return shlex.split(body, comments=True, posix=True)
        index += 1
    raise ValueError(f'PKGBUILD 的 {name}=() 未闭合')


def _recipe_assignments(text):
    import shlex
    values = {}
    for name in ('_realname', 'pkgver', 'pkgrel'):
        match = re.search(r'(?m)^\s*' + re.escape(name) + r'\s*=\s*([^\n#]+)', text)
        if not match:
            raise ValueError(f'PKGBUILD 缺少 {name}')
        parts = shlex.split(match.group(1), comments=True, posix=True)
        if len(parts) != 1 or not parts[0]:
            raise ValueError(f'PKGBUILD 的 {name} 不是固定值')
        values[name] = parts[0]
    return values


def _expand_recipe_words(words, values):
    expanded = []
    variable = re.compile(r'\$\{([A-Za-z_][A-Za-z0-9_]*)\}|\$([A-Za-z_][A-Za-z0-9_]*)')
    for word in words:
        def substitute(match):
            name = match.group(1) or match.group(2)
            if name not in values:
                raise ValueError(f'PKGBUILD source 使用未固定变量：{name}')
            return values[name]
        word = variable.sub(substitute, word)
        brace = re.fullmatch(r'(.+)\{,([^{}]+)\}', word)
        expanded.extend((brace.group(1), brace.group(1) + brace.group(2)) if brace else (word,))
    return expanded


def _srcinfo_fields(data):
    fields = {}
    for line in data.decode('utf-8').splitlines():
        match = re.match(r'^\s*([a-z0-9_]+)\s*=\s*(.*?)\s*$', line)
        if match:
            fields.setdefault(match.group(1), []).append(match.group(2))
    return fields


def _source_target(entry):
    target, separator, remote = entry.partition('::')
    if separator:
        return str(member_path(target))
    parsed = urlsplit(entry)
    return PurePosixPath(unquote(parsed.path)).name


def _verify_lzip_recipe(pkbuild, srcinfo, source_root, version, homepage, members):
    recipe = pkbuild.decode('utf-8')
    assignments = _recipe_assignments(recipe)
    expected_version = version.split(':')[-1].rsplit('-', 1)
    if (len(expected_version) != 2 or assignments['pkgver'] != expected_version[0]
            or assignments['pkgrel'] != expected_version[1]
            or assignments['_realname'] != source_root.removeprefix('mingw-w64-')):
        raise ValueError('gettext PKGBUILD 名称或版本与已安装包不符')
    fields = _srcinfo_fields(srcinfo)
    if (fields.get('pkgbase') != [source_root] or fields.get('pkgver') != [expected_version[0]]
            or fields.get('pkgrel') != [expected_version[1]]):
        raise ValueError('gettext .SRCINFO 名称或版本与已安装包不符')

    declared_source = _expand_recipe_words(_shell_array(recipe, 'source'), assignments)
    declared_sums = _shell_array(recipe, 'sha256sums')
    srcinfo_source = fields.get('source', [])
    srcinfo_sums = fields.get('sha256sums', [])
    if declared_source != srcinfo_source or declared_sums != srcinfo_sums:
        raise ValueError('gettext PKGBUILD 与 .SRCINFO 的 source/SHA-256 不一致')
    if len(srcinfo_source) != len(srcinfo_sums) or not srcinfo_source:
        raise ValueError('gettext source 与 SHA-256 数量不匹配或为空')

    homepage_host = urlsplit(homepage).hostname
    if not homepage_host:
        raise ValueError('gettext 包缺少有效上游主页')
    homepage_host = homepage_host.lower().rstrip('.')
    site_root = homepage_host[4:] if homepage_host.startswith('www.') else homepage_host
    matched = set()
    for entry, checksum in zip(srcinfo_source, srcinfo_sums):
        target = _source_target(entry)
        if not target.endswith('.tar.lz'):
            continue
        remote = entry.partition('::')[2] or entry
        parsed = urlsplit(remote)
        if (parsed.scheme != 'https' or not parsed.hostname or parsed.username or parsed.password
                or parsed.port not in (None, 443) or parsed.query or parsed.fragment):
            raise ValueError('gettext 上游源码 URL 格式无效')
        host = parsed.hostname.lower().rstrip('.')
        if host != site_root and not host.endswith('.' + site_root):
            raise ValueError('gettext 上游源码 URL 与包主页不属于同一站点')
        if not re.fullmatch(r'[0-9a-fA-F]{64}', checksum):
            raise ValueError('gettext 上游 .tar.lz 缺少固定 SHA-256')
        candidates = [name for name in members if name == source_root + '/' + target]
        if len(candidates) != 1:
            raise ValueError('gettext 上游源码 URL 未对应唯一的归档成员')
        digest = members[candidates[0]]
        if digest != checksum.lower():
            raise ValueError('gettext 上游源码成员 SHA-256 与 PKGBUILD/.SRCINFO 不符')
        matched.add(candidates[0])
    if len(matched) != 1 or matched != set(members):
        raise ValueError('gettext 必须且只能包含配方固定的一个 .tar.lz 上游实体')
    return len(matched)


def validate_source_archive(path, package=None):
    # 调用方先验证外层官方签名；这里核对真实上游实体、配方与内容摘要。
    names = []
    records = {}
    git_roots = set()
    lzip_members = {}
    gettext_package = package is not None and package.get('base') == 'mingw-w64-gettext'
    source_root = package['base'] if gettext_package else None
    srcinfo = None
    pkbuild = None
    with open_tar(path) as tar:
        for member in tar:
            if not member.isfile(): continue
            name = member_path(member.name); names.append(name)
            parts = name.split('/')
            if gettext_package and name == source_root + '/.SRCINFO':
                if member.size > 4 * 1024 * 1024:
                    raise ValueError('.SRCINFO 异常过大')
                srcinfo = tar.extractfile(member).read()
            elif gettext_package and name == source_root + '/PKGBUILD':
                if member.size > 4 * 1024 * 1024:
                    raise ValueError('PKGBUILD 异常过大')
                pkbuild = tar.extractfile(member).read()
            if gettext_package and name.endswith('.tar.lz'):
                if name in lzip_members:
                    raise ValueError(f'源码归档重复包含 .tar.lz 实体：{name}')
                lzip_members[name] = _sha256_stream(tar.extractfile(member))
            if parts[-1] in ('config', 'HEAD', 'packed-refs'):
                git_roots.add('/'.join(parts[:-1]))
                records[name] = tar.extractfile(member).read(4 * 1024 * 1024 + 1)
                if len(records[name]) > 4 * 1024 * 1024:
                    raise ValueError('Git 元数据异常过大')
            elif len(parts) >= 4 and parts[-3:-1] == ['objects', 'pack']:
                root = '/'.join(parts[:-3]); git_roots.add(root)
                if parts[-1].endswith('.pack'):
                    config = records.get(root + '/config', b'')
                    match = re.search(rb'(?im)^\s*objectformat\s*=\s*(sha1|sha256)\s*$', config)
                    algorithm = match.group(1).decode().lower() if match else 'sha1'
                    records[name] = _pack_digest(tar.extractfile(member), member.size, algorithm)
                elif parts[-1].endswith('.idx'):
                    if member.size > 64 * 1024 * 1024: raise ValueError('Git pack index 异常过大')
                    records[name] = {'data': tar.extractfile(member).read()}
    if not any(n.endswith('/PKGBUILD') for n in names):
        raise ValueError(f'缺少 PKGBUILD：{path}')
    if gettext_package:
        if pkbuild is None or srcinfo is None:
            raise ValueError('gettext 源码包缺少同目录的 PKGBUILD 或 .SRCINFO')
        _verify_lzip_recipe(pkbuild, srcinfo, source_root, package['version'],
                            package['homepage'], lzip_members)
        return
    ordinary = any(n.endswith(('.tar.gz', '.tar.xz', '.tar.bz2', '.tar.zst', '.zip', '.tgz', '.c', '.h', '.cpp', '.py')) or '/.git/objects/' in n for n in names)
    if ordinary or any(_valid_git_mirror(root, records) for root in git_roots):
        return
    raise ValueError(f'源码包没有上游源码实体或有效 Git 镜像：{path}')


def prepare(output, locked=None, lock_path=DEFAULT_LOCK, *, cache=None):
    require_cloud_windows()
    if output.exists():
        raise ValueError('依赖归档目录必须不存在')
    output.mkdir(parents=True)
    # 只恢复归档与签名。本轮仍解析实际安装集合、核对审核锁并逐包验签。
    with verification_keyring(output / 'signature-logs') as keyring:
        return prepare_packages(output, locked, lock_path, keyring, cache=cache)


def prepare_packages(output, locked, lock_path, keyring, *, cache=None):
    archive_names = {'binary': set(), 'source': set()}
    downloaded_files = set()

    def fetch_package(url, target, digest=None):
        if cache is None:
            return download(url, target, digest)
        kind = target.parent.name
        cached = cache / kind / target.name
        if not cached.is_file():
            downloaded_files.add(cached)
        actual = download(url, cached, digest)
        archive_names[kind].add(target.name.casefold())
        target.parent.mkdir(parents=True, exist_ok=True)
        if not target.exists():
            shutil.copyfile(cached, target)
        return actual

    old = json.loads(locked.read_text(encoding='utf-8')) if locked else None
    if old and old['upstream_lock_sha256'] != load_lock(lock_path)['_sha256']:
        raise ValueError('expanded lock 与上游锁不一致')
    if old:
        binaries = []
        for p in old['packages']:
            target = output / 'binary' / p['binary']['filename']
            fetch_package(p['binary']['url'], target, p['binary']['sha256'])
            signature = target.with_suffix(target.suffix + '.sig')
            fetch_package(p['binary']['url'] + '.sig', signature, p['binary'].get('signature_sha256'))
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
        b['sha256'] = fetch_package(b['url'], dest, expected.get('binary', {}).get('sha256'))
        sig = dest.with_suffix(dest.suffix + '.sig')
        fetch_package(b['url'] + '.sig', sig, expected.get('binary', {}).get('signature_sha256'))
        b['signature_sha256'] = verify_signature(sig, dest, output / 'signature-logs', keyring=keyring)
        s = p['source']
        if s['filename'] not in sources:
            src = output / 'source' / s['filename']
            digest = fetch_package(s['url'], src, expected.get('source', {}).get('sha256'))
            sig = src.with_suffix(src.suffix + '.sig')
            fetch_package(s['url'] + '.sig', sig, expected.get('source', {}).get('signature_sha256'))
            signature_digest = verify_signature(sig, src, output / 'signature-logs', keyring=keyring)
            validate_source_archive(src, p)
            sources[s['filename']] = (digest, signature_digest)
        s['sha256'], s['signature_sha256'] = sources[s['filename']]
        print('已验签归档', p['name'], p['version'], flush=True)
    collect_licenses(output, packages, old_by_name)
    if cache is not None:
        # 版本更新只补下载缺项，保存前剔除这轮未使用的旧包和签名。
        retained = 0
        for kind, names in archive_names.items():
            for path in (cache / kind).iterdir():
                if path.is_file():
                    if path.name.casefold() in names:
                        retained += 1
                    else:
                        path.unlink()
        print(f'MSYS2 archives and signatures: reused={retained - len(downloaded_files)} '
              f'downloaded={len(downloaded_files)} retained={retained}', flush=True)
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
