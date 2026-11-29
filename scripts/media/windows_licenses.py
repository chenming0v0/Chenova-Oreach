# SPDX-License-Identifier: AGPL-3.0-only
"""从已验签的 MSYS2 包和对应源码选择许可实体；不执行配方或访问在线许可文本。"""
from contextlib import contextmanager
import hashlib
from pathlib import PurePosixPath
import re
import shutil
import subprocess
import tarfile
import tempfile
import zipfile

from archive_io import safe_path, sha256

NOTICE = re.compile(r'(?:licen[cs]e|copying|copyright|notice|unlicense)(?:[._-].*)?$', re.I)
CODE_SUFFIXES = {'.c', '.h', '.cpp', '.py', '.awk', '.cmake', '.in', '.sh'}
ARCHIVES = ('.tar.gz', '.tar.xz', '.tar.bz2', '.tgz', '.zip')
# 已核对相应 PKGBUILD：这些子目录属于实际构建组件；测试、示例和 vendored 树不递归收集。
SOURCE_COMPONENTS = {
    'mingw-w64-gdb': {'gdb/COPYING'},
    'mingw-w64-lz4': {'lib/LICENSE', 'programs/COPYING'},
    'mingw-w64-tcl': {'libtommath/LICENSE'},
}
# 此版本没有独立许可正文；保留发布者原始公有领域声明，版本或配方变化必须重新审核。
PUBLIC_DOMAIN_RECIPE = {
    ('mingw-w64-windows-default-manifest', '20260815-1'): (
        'c01b38f7f32970b42d2c9ab834d35eb69fb71a0f3de30a0340ce30e40cd203e8',
        'f2bfbcd92ab28d8671dda5a1485aae150ce5d5faf4395a6a4462cacd2a6fb60a'),
}


@contextmanager
def open_tar(path):
    """云端复用 zstd；文件审计可用 Python zstandard，均完整检查解压结果。"""
    if not str(path).endswith('.zst'):
        with tarfile.open(path, 'r|*') as tar:
            yield tar
        return
    try:
        import zstandard
    except ImportError:
        proc = subprocess.Popen(['zstd', '-dc', str(path)], stdout=subprocess.PIPE)
        try:
            with tarfile.open(fileobj=proc.stdout, mode='r|') as tar:
                yield tar
                shutil.copyfileobj(proc.stdout, _Discard())
            if proc.wait() != 0:
                raise ValueError(f'包解压失败：{path}')
        finally:
            proc.stdout.close()
            if proc.poll() is None:
                proc.kill(); proc.wait()
    else:
        with path.open('rb') as source, zstandard.ZstdDecompressor().stream_reader(source) as stream:
            with tarfile.open(fileobj=stream, mode='r|') as tar:
                yield tar
                shutil.copyfileobj(stream, _Discard())


class _Discard:
    def write(self, data):
        return len(data)


def member_path(name):
    while name.startswith('./'):
        name = name[2:]
    return str(safe_path(name))


def notice_name(name):
    path = PurePosixPath(name)
    return bool(NOTICE.fullmatch(path.name)) and path.suffix.lower() not in CODE_SUFFIXES


def binary_notice(name):
    # share 下保留包维护者提供的许可目录及文档/数据目录里的明确许可文件。
    return name.startswith('ucrt64/share/') and ('/licenses/' in name or notice_name(name))


def source_notice(name, package, installed):
    parts = PurePosixPath(name).parts
    relative = '/'.join(parts[1:])
    if not notice_name(name):
        return False
    if len(parts) == 2 or relative == 'debian/copyright':
        return True
    if relative in SOURCE_COMPONENTS.get(package['base'], set()):
        return True
    # Tcl 的已安装扩展各有许可；只取确实包含在二进制包中的扩展。
    return (package['base'] == 'mingw-w64-tcl' and len(parts) == 4 and parts[1] == 'pkgs'
            and any(p.startswith(f'ucrt64/lib/{parts[2]}/') for p in installed))


def _notice(data, members, role='license'):
    if not data.strip():
        raise ValueError(f'许可证为空：{members}')
    return {'data': data, 'members': members, 'role': role}


def read_binary(path, package):
    notices, installed, metadata = [], set(), None
    with open_tar(path) as tar:
        for member in tar:
            if not member.isfile():
                continue
            name = member_path(member.name)
            installed.add(name)
            if name == '.PKGINFO':
                metadata = tar.extractfile(member).read().decode('utf-8')
            elif binary_notice(name):
                notices.append(_notice(tar.extractfile(member).read(), [name]))
    fields = {}
    for line in (metadata or '').splitlines():
        if ' = ' in line:
            key, value = line.split(' = ', 1)
            fields.setdefault(key, []).append(value)
    for key, expected in [('pkgname', [package['name']]), ('pkgver', [package['version']]),
                          ('pkgbase', [package['base']]), ('license', package['license'])]:
        if fields.get(key) != expected:
            raise ValueError(f'二进制元数据与观测/锁不符：{path.name}: {key}')
    return notices, installed


def read_source(path, package, installed):
    notices = []
    public_domain = PUBLIC_DOMAIN_RECIPE.get((package['base'], package['version']))
    manifest_source = None
    with open_tar(path) as tar:
        for member in tar:
            if not member.isfile():
                continue
            name = member_path(member.name)
            if source_notice(name, package, installed):
                notices.append(_notice(tar.extractfile(member).read(), [name]))
            elif name.endswith('/PKGBUILD') and (package['base'], package['version']) in PUBLIC_DOMAIN_RECIPE:
                data = tar.extractfile(member).read()
                if (hashlib.sha256(data).hexdigest() != public_domain[0] or
                        package['license'] != ['custom:Public Domain']):
                    raise ValueError('公有领域原始声明发生变化，需重新审核')
                notices.append(_notice(data, [name], 'public-domain-declaration'))
            elif public_domain and name == package['base'] + '/genrc.py':
                manifest_source = hashlib.sha256(tar.extractfile(member).read()).hexdigest()
            elif name.endswith(ARCHIVES):
                # 只展开上游归档一层，逐项读取；不运行源码，不落盘整个源码树。
                with tempfile.SpooledTemporaryFile(max_size=8 * 1024**2) as stream:
                    shutil.copyfileobj(tar.extractfile(member), stream)
                    stream.seek(0)
                    if name.endswith('.zip'):
                        with zipfile.ZipFile(stream) as inner:
                            for entry in inner.infolist():
                                if not entry.is_dir() and source_notice(entry.filename, package, installed):
                                    nested = member_path(entry.filename)
                                    notices.append(_notice(inner.read(entry), [name, nested]))
                    else:
                        with tarfile.open(fileobj=stream, mode='r|*') as inner:
                            for entry in inner:
                                if entry.isfile() and source_notice(entry.name, package, installed):
                                    nested = member_path(entry.name)
                                    notices.append(_notice(inner.extractfile(entry).read(), [name, nested]))
    if public_domain and (manifest_source != public_domain[1] or
                          not any(n['role'] == 'public-domain-declaration' for n in notices)):
        raise ValueError('公有领域源码或原始声明缺失/变化，需重新审核')
    return notices


def gpl_version(data):
    match = re.search(rb'^\s*GNU GENERAL PUBLIC LICENSE\s+Version ([23]),', data)
    return match.group(1).decode() if match else None


def gpl_references(data):
    versions = {v.decode() for v in re.findall(rb'/usr/share/common-licenses/GPL-([23])', data)}
    if re.search(rb'^\s*GNU LESSER GENERAL PUBLIC LICENSE\s+Version 3,', data):
        versions.add('3')
    return versions


def write_notices(output, package, notices, expected=None):
    records, seen = [], set()
    ordered = sorted(notices, key=lambda n: (n['origin']['kind'], n['origin']['filename'], n['members']))
    for index, item in enumerate(ordered):
        origin = item['origin']
        # 原始层级保存在 origin，输出使用稳定序号，避免 Windows 路径过长和同名覆盖。
        identity = (origin['kind'], origin['filename'], tuple(item['members']))
        if identity in seen:
            raise ValueError(f'重复的许可实体来源：{identity}')
        seen.add(identity)
        relative = f'licenses/{package["name"]}/{index:03d}-{PurePosixPath(item["members"][-1]).name}'
        safe_path(relative)
        destination = output / relative
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(item['data'])
        records.append({'path': relative, 'sha256': sha256(destination), 'role': item['role'],
                        'origin': {**origin, 'members': item['members']}})
    records.sort(key=lambda r: r['path'])
    if not records:
        raise ValueError(f'缺少实际许可证文件：{package["name"]}')
    if expected is not None and records != expected:
        raise ValueError(f'许可证实体与 expanded lock 不一致：{package["name"]}')
    return records


def collect_licenses(output, packages, expected=None):
    """调用方须先验签全部 binary/source；读取时再次核对归档 hash。"""
    expected = expected or {}
    binaries, installed = {}, {}
    def bind(package, kind, notices):
        origin = {'kind': kind, 'filename': package[kind]['filename'], 'sha256': package[kind]['sha256']}
        return [{**n, 'origin': origin} for n in notices]
    def archive(package, kind):
        path = output / kind / package[kind]['filename']
        if sha256(path) != package[kind]['sha256']:
            raise ValueError(f'已验签包的 hash 发生变化：{path.name}')
        return path
    for package in packages:
        notices, files = read_binary(archive(package, 'binary'), package)
        binaries[package['name']] = bind(package, 'binary', notices)
        installed[package['name']] = files
    # 公共 GPL 正文也取自本次已验签包，记录真实来源，禁止取系统目录或在线模板。
    common = {}
    for notices in binaries.values():
        for notice in notices:
            if version := gpl_version(notice['data']):
                common.setdefault(version, notice)
    for package in packages:
        notices = list(binaries[package['name']])
        if not notices:
            peers = [p for p in packages if p['base'] == package['base'] and p['version'] == package['version']
                     and p['license'] == package['license'] and binaries[p['name']]]
            if peers:
                # 只共享同源码、同版本、同许可声明的 split package，优先主包。
                peer = min(peers, key=lambda p: (p['name'].removeprefix('mingw-w64-ucrt-x86_64-') !=
                                                package['base'].removeprefix('mingw-w64-'), p['name']))
                notices = list(binaries[peer['name']])
            else:
                notices = bind(package, 'source', read_source(archive(package, 'source'), package,
                                                               installed[package['name']]))
        present = {gpl_version(n['data']) for n in notices}
        required = set().union(*(gpl_references(n['data']) for n in notices))
        for version in sorted(required - present):
            if version not in common:
                raise ValueError(f'缺少被许可正文引用的 GPL-{version}：{package["name"]}')
            notices.append(common[version])
        old = expected.get(package['name'])
        package['license_files'] = write_notices(output, package, notices,
                                                old['license_files'] if old is not None else None)
