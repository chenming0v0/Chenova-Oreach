# SPDX-License-Identifier: AGPL-3.0-only
"""许可归档的纯文件 fixture；只读写文件/hash，不启动媒体、构建或测试 runner。"""
import argparse
import copy
import hashlib
import io
from pathlib import Path
import sys
import tarfile
import zipfile

REPO = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(REPO / 'scripts/media'))
from archive_io import sha256
from windows_dependencies import validate_source_archive
from windows_licenses import collect_licenses, read_source


def tar_bytes(files):
    stream = io.BytesIO()
    with tarfile.open(fileobj=stream, mode='w:gz') as tar:
        for name, data in files:
            member = tarfile.TarInfo(name)
            member.size = len(data)
            tar.addfile(member, io.BytesIO(data))
    return stream.getvalue()


def package(root, short, binary=(), source=(), base=None, license=None, version='1-1'):
    p = {'name': 'mingw-w64-ucrt-x86_64-' + short, 'base': 'mingw-w64-' + (base or short),
         'version': version, 'license': license or ['spdx:MIT']}
    metadata = '\n'.join(f'{k} = {v}' for k, v in [('pkgname', p['name']), ('pkgbase', p['base']),
                                                   ('pkgver', version), *[('license', x) for x in p['license']]])
    for kind, files in [('binary', [('.PKGINFO', metadata.encode()), *binary]),
                        ('source', [(p['base'] + '/PKGBUILD', b'source=(project.tar.gz)\n'), *source])]:
        path = root / kind / (p['name'] + '.tar.gz')
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(tar_bytes(files))
        p[kind] = {'filename': path.name, 'sha256': sha256(path)}
    return p


def gettext_fixture(root, *, source_url='https://ftp.gnu.org/pub/gnu/gettext/gettext-1.0.tar.lz',
                    recipe_url=None, expected_sha=None, include_source=True, include_srcinfo=True,
                    include_helper=False, source_entries=None, checksum_entries=None,
                    empty_source=False, extra_lzip=False):
    root.mkdir(parents=True, exist_ok=True)
    source_data = b'fixed gettext upstream source fixture'
    source_sha = hashlib.sha256(source_data).hexdigest()
    target = 'gettext-1.0.tar.lz'
    source_entries = source_entries if source_entries is not None else [source_url, source_url + '.sig']
    checksum_entries = checksum_entries if checksum_entries is not None else [expected_sha or source_sha, 'SKIP']
    recipe_url = recipe_url or 'https://ftp.gnu.org/pub/gnu/${_realname}/${_realname}-${pkgver}.tar.lz{,.sig}'
    source_array = '()' if empty_source else '(' + recipe_url + ')'
    build = ('_realname=gettext\npkgver=1.0\npkgrel=1\nsource=' + source_array + '\n'
             'sha256sums=(' + ' '.join(checksum_entries) + ')\n').encode()
    info = ['pkgbase = mingw-w64-gettext', 'pkgver = 1.0', 'pkgrel = 1',
            *[f'source = {item}' for item in source_entries],
            *[f'sha256sums = {item}' for item in checksum_entries]]
    members = [('mingw-w64-gettext/PKGBUILD', build)]
    if include_srcinfo:
        members.append(('mingw-w64-gettext/.SRCINFO', ('\n'.join(info) + '\n').encode()))
    if include_source:
        members.append(('mingw-w64-gettext/' + target, source_data))
    if include_helper:
        members.append(('mingw-w64-gettext/helper.py', b'print("source")'))
    if extra_lzip:
        members.append(('mingw-w64-gettext/unlisted.tar.lz', b'unlisted source'))
    archive = root / 'gettext-source.tar.gz'
    archive.write_bytes(tar_bytes(members))
    package_info = {'base': 'mingw-w64-gettext', 'version': '1.0-1',
                    'homepage': 'https://www.gnu.org/software/gettext/'}
    return archive, package_info

def rejected(action, message):
    try:
        action()
    except ValueError as error:
        assert message in str(error), str(error)
    else:
        raise AssertionError('应拒绝：' + message)


def check_file_fixtures(root):
    root.mkdir(parents=True, exist_ok=True)
    checks = []
    def done(name):
        checks.append(name)
    def members(p):
        return [r['origin']['members'][-1] for r in p['license_files']]

    normal = root / 'paths'
    cmake = package(normal, 'cmake', binary=[
        ('ucrt64/share/doc/cmake/LICENSE.rst', b'cmake notice'),
        ('ucrt64/share/doc/cmake/cmrapidhash/LICENSE', b'rapidhash notice'),
        ('ucrt64/share/doc/cmake/cmsys/Copyright.txt', b'cmsys notice'),
        ('ucrt64/share/doc/cmake/README.rst', b'unrelated documentation')])
    icu = package(normal, 'icu', binary=[('ucrt64/share/icu/78.3/LICENSE', b'icu notice')])
    collect_licenses(normal, [cmake, icu])
    assert len(cmake['license_files']) == 3 and len(icu['license_files']) == 1
    assert all('README' not in n for n in members(cmake))
    done('doc、数据目录及多个组件许可')
    locked = copy.deepcopy({p['name']: p for p in [cmake, icu]})
    collect_licenses(normal, [cmake, icu], locked)
    done('相同实体精确重放')
    changed = copy.deepcopy(locked)
    changed[cmake['name']]['license_files'][0]['sha256'] = '0' * 64
    rejected(lambda: collect_licenses(normal, [cmake, icu], changed), 'expanded lock')
    done('许可 hash 漂移拒绝')
    for p in [cmake, icu]:
        for notice in p['license_files']:
            assert sha256(normal / notice['path']) == notice['sha256']
    done('落盘正文 hash 与记录一致')

    src = root / 'source'
    gpl = b'GNU GENERAL PUBLIC LICENSE\nVersion 2, June 1991\nfixture body'
    donor = package(src, 'binutils', binary=[('ucrt64/share/licenses/binutils/COPYING', gpl)])
    ca = package(src, 'ca-certificates', license=['MPL', 'GPL'], source=[
        ('mingw-w64-ca-certificates/upstream.tar.xz', tar_bytes([
            ('ca-certificates/debian/copyright', b'Mozilla Public License\n/usr/share/common-licenses/GPL-2'),
            ('ca-certificates/examples/LICENSE', b'unrelated example'),
            ('ca-certificates/mozilla/certdata.txt', b'certificate data')]))])
    collect_licenses(src, [ca, donor])
    assert members(ca) == ['ucrt64/share/licenses/binutils/COPYING', 'ca-certificates/debian/copyright']
    assert ca['license_files'][1]['origin']['sha256'] == ca['source']['sha256']
    assert ca['license_files'][0]['origin']['filename'] == donor['binary']['filename']
    done('Debian copyright 与实际包 GPL 引用补齐')
    rejected(lambda: collect_licenses(src, [ca]), 'GPL-2')
    done('被引用正文缺失拒绝')

    split = root / 'split'
    declaration = ['spdx:GPL-3.0-or-later WITH GCC-exception-3.1 AND GFDL-1.3-or-later']
    gcc = package(split, 'gcc', license=declaration, binary=[
        ('ucrt64/share/licenses/gcc/COPYING3', b'GPL-3 fixture'),
        ('ucrt64/share/licenses/gcc/COPYING.RUNTIME', b'GCC exception fixture')])
    cc = package(split, 'cc-libs', base='gcc', license=declaration)
    collect_licenses(split, [cc, gcc])
    assert cc['license'] == declaration and len(cc['license_files']) == 2
    assert all(n['origin']['filename'] == gcc['binary']['filename'] for n in cc['license_files'])
    done('SPDX 表达式原样保留、同版本拆分包')
    wrong = copy.deepcopy(gcc); wrong['version'] = '2-1'
    rejected(lambda: collect_licenses(split, [wrong]), 'pkgver')
    done('归档实际版本不符拒绝')
    old = package(split, 'old-gcc', base='gcc', license=declaration, version='0-1',
                  binary=[('ucrt64/share/licenses/gcc/COPYING', b'old notice')])
    rejected(lambda: collect_licenses(split, [cc, old]), '缺少实际许可证')
    done('跨版本拆分包不借用许可')

    for short, binary, error in [('empty', [('ucrt64/share/licenses/empty/LICENSE', b' \n')], '许可证为空'),
                                 ('missing', [], '缺少实际许可证')]:
        area = root / short
        p = package(area, short, binary=binary)
        rejected(lambda: collect_licenses(area, [p]), error)
        done(error)
    bad = copy.deepcopy(cmake); bad['binary']['sha256'] = '0' * 64
    rejected(lambda: collect_licenses(normal, [bad]), 'hash 发生变化')
    done('归档 hash 漂移拒绝')

    component = root / 'component'
    tcl = package(component, 'tcl', binary=[('ucrt64/lib/tdbc1.0/pkgIndex.tcl', b'tcl')], source=[
        ('mingw-w64-tcl/upstream.tar.gz', tar_bytes([
            ('tcl1/license.terms', b'tcl notice'), ('tcl1/libtommath/LICENSE', b'math notice'),
            ('tcl1/pkgs/tdbc1.0/license.terms', b'installed extension notice'),
            ('tcl1/pkgs/sqlite1.0/license.terms', b'not installed'),
            ('tcl1/tests/license.terms', b'test fixture')]))])
    collect_licenses(component, [tcl])
    assert len(tcl['license_files']) == 3
    assert not any('sqlite' in n or '/tests/' in n for n in members(tcl))
    done('只选实际 Tcl 扩展及构建组件')
    gdb = package(component, 'gdb', source=[('mingw-w64-gdb/gdb.tar.gz', tar_bytes([
        ('gdb1/COPYING', b'root notice'), ('gdb1/gdb/COPYING', b'actual gdb notice'),
        ('gdb1/gdb/copying.c', b'not a license text'), ('gdb1/gdb/copyright.py', b'not a license text')]))])
    collect_licenses(component, [gdb])
    assert len(gdb['license_files']) == 2
    done('嵌套主组件许可、排除同名源码')

    archive = root / 'fixture.tar.gz'
    archive.write_bytes(tar_bytes([('recipe/PKGBUILD', b'source=(url)')]))
    rejected(lambda: validate_source_archive(archive), '没有上游源码实体')
    archive.write_bytes(tar_bytes([('recipe/PKGBUILD', b'source=(genrc.py)'), ('recipe/genrc.py', b'print("source")')]))
    validate_source_archive(archive)
    done('纯配方拒绝、Python 源码实体接受')
    gettext, gettext_package = gettext_fixture(root / 'gettext-valid')
    validate_source_archive(gettext, gettext_package)
    done('gettext .tar.lz 经 PKGBUILD/.SRCINFO 变量展开、源站与固定 SHA 验证')
    gettext, gettext_package = gettext_fixture(root / 'gettext-no-source', include_source=False)
    rejected(lambda: validate_source_archive(gettext, gettext_package), '未对应唯一的归档成员')
    done('gettext 缺少配方声明的源码实体时拒绝')
    gettext, gettext_package = gettext_fixture(root / 'gettext-no-source-helper',
                                                 include_source=False, include_helper=True)
    rejected(lambda: validate_source_archive(gettext, gettext_package), '未对应唯一的归档成员')
    done('gettext 缺少 .tar.lz 时不接受 helper.py 普通实体回退')
    gettext, gettext_package = gettext_fixture(root / 'gettext-missing-srcinfo-helper',
                                                 include_source=False, include_srcinfo=False,
                                                 include_helper=True)
    rejected(lambda: validate_source_archive(gettext, gettext_package), '缺少同目录的 PKGBUILD 或 .SRCINFO')
    done('gettext 缺少 .SRCINFO 时不接受 helper.py 普通实体回退')
    gettext, gettext_package = gettext_fixture(root / 'gettext-wrong-version-helper',
                                                 include_source=False, include_helper=True)
    gettext_package['version'] = '1.0-2'
    rejected(lambda: validate_source_archive(gettext, gettext_package), 'PKGBUILD 名称或版本')
    done('gettext 版本不符且缺少 .tar.lz 时不接受 helper.py 普通实体回退')
    gettext, gettext_package = gettext_fixture(root / 'gettext-extra-lzip', extra_lzip=True)
    rejected(lambda: validate_source_archive(gettext, gettext_package), '必须且只能包含配方固定的一个')
    done('gettext 未声明的额外 .tar.lz 实体拒绝')
    gettext, gettext_package = gettext_fixture(root / 'gettext-empty', source_entries=[],
                                                 checksum_entries=[], empty_source=True)
    rejected(lambda: validate_source_archive(gettext, gettext_package), 'source 与 SHA-256 数量不匹配或为空')
    done('gettext 空 source 配方拒绝')
    evil = 'https://attacker.invalid/pub/gettext/gettext-1.0.tar.lz'
    gettext, gettext_package = gettext_fixture(root / 'gettext-wrong-url', source_url=evil,
        recipe_url='https://attacker.invalid/pub/gettext/${_realname}-${pkgver}.tar.lz{,.sig}')
    rejected(lambda: validate_source_archive(gettext, gettext_package), '不属于同一站点')
    done('gettext 错误上游 URL 拒绝')
    gettext, gettext_package = gettext_fixture(root / 'gettext-srcinfo-drift',
        source_url=evil)
    rejected(lambda: validate_source_archive(gettext, gettext_package), 'PKGBUILD 与 .SRCINFO')
    done('gettext PKGBUILD 与 .SRCINFO 来源声明漂移拒绝')
    gettext, gettext_package = gettext_fixture(root / 'gettext-hash-drift', expected_sha='0' * 64)
    rejected(lambda: validate_source_archive(gettext, gettext_package), '成员 SHA-256')
    done('gettext 来源摘要漂移拒绝')
    gettext, gettext_package = gettext_fixture(root / 'gettext-missing-srcinfo', include_srcinfo=False)
    rejected(lambda: validate_source_archive(gettext, gettext_package), '缺少同目录的 PKGBUILD 或 .SRCINFO')
    done('gettext 缺少 .SRCINFO 拒绝')
    manifest = package(root / 'manifest', 'windows-default-manifest', version='20260815-1', license=['custom:Public Domain'])
    rejected(lambda: read_source(root / 'manifest/source' / manifest['source']['filename'], manifest, set()), '需重新审核')
    done('公有领域声明 hash 变化拒绝')

    stream = io.BytesIO()
    with zipfile.ZipFile(stream, 'w') as z:
        z.writestr('project/LICENSE', 'zip notice')
        z.writestr('project/examples/LICENSE', 'excluded example')
    zpackage = package(root / 'zip', 'zip-project', source=[('recipe/project.zip', stream.getvalue())])
    collect_licenses(root / 'zip', [zpackage])
    assert members(zpackage) == ['project/LICENSE']
    done('嵌套 ZIP 文件许可')
    malicious = package(root / 'traversal', 'traversal', source=[
        ('recipe/project.tar.gz', tar_bytes([('../LICENSE', b'escape')]))])
    rejected(lambda: collect_licenses(root / 'traversal', [malicious]), '不安全')
    done('归档成员路径越界拒绝')
    return checks


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--work', type=Path, required=True)
    args = parser.parse_args()
    for check in check_file_fixtures(args.work):
        print('PASS', check)
