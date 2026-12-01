# SPDX-License-Identifier: AGPL-3.0-only
"""静态核验 Android JCodec 的发布坐标、来源实体和混合许可。"""
import argparse
import json
from pathlib import Path
import re
import tarfile
import xml.etree.ElementTree as ET
import zipfile

from archive_io import sha256
from source_lock import DEFAULT_LOCK, REPO, dump, load_lock

LICENSE_FILES = (
    'LICENSE',
    'src/main/java/org/jcodec/common/Preconditions.java',
    'src/main/java/org/jcodec/common/StringUtils.java',
    'src/test/java/org/jcodec/HexDump.java',
)
LICENSE = 'BSD-2-Clause AND Apache-2.0'


def validate_metadata(lock, root=REPO):
    packages = {p['id']: p for p in lock['packages']}
    package = packages['jcodec']
    maven = package['maven']
    coordinates = f'org.jcodec:jcodec:{package["version"]}'
    gradle = (root / 'androidApp/build.gradle.kts').read_text(encoding='utf-8')
    declared = re.findall(r'implementation\(\s*"(org\.jcodec:jcodec:[^"]+)"\s*\)', gradle)
    if maven['coordinates'] != coordinates or declared != [coordinates]:
        raise ValueError('JCodec 来源版本与 Android Maven 坐标不一致')
    revision = package['revision']
    if package['archive_url'] != f'https://codeload.github.com/jcodec/jcodec/tar.gz/{revision}':
        raise ValueError('JCodec 归档没有绑定固定官方 commit')
    if not revision.startswith(maven['revision_evidence']['value']):
        raise ValueError('JCodec commit 与发布构建记录不一致')
    if package['license'] != LICENSE or package['license_files'] != list(LICENSE_FILES):
        raise ValueError('JCodec 混合许可或原始声明集合不完整')
    catalog = json.loads((root / 'licenses/media/catalog.json').read_text(encoding='utf-8'))
    entity = next(p for p in catalog['packages'] if p['id'] == 'jcodec')
    if (catalog['lock_sha256'] != lock['_sha256'] or entity['revision'] != revision
            or entity['license'] != LICENSE):
        raise ValueError('JCodec catalog 与来源锁不一致')
    expected = [{'path': f'{package["source_subdir"]}/{name}',
                 'sha256': sha256(root / 'licenses/media/upstream' / package['source_subdir'] / name)}
                for name in LICENSE_FILES]
    if entity['files'] != expected:
        raise ValueError('JCodec 原始许可声明与 catalog 不一致')
    refs = package.get('license_text_refs', [])
    if len(refs) != 1 or refs[0]['license'] != 'Apache-2.0':
        raise ValueError('JCodec 缺少 Apache-2.0 完整正文引用')
    ref = refs[0]
    owner = packages[ref['package']]
    text_path = root / 'licenses/media/upstream' / owner['source_subdir'] / ref['path']
    if ref['path'] not in owner['license_files'] or sha256(text_path) != ref['sha256']:
        raise ValueError('JCodec Apache 正文未由现有源码包收录或摘要发生变化')
    return package


def verify_release(package, archive, maven_dir, root=REPO):
    maven = package['maven']
    version = package['version']
    paths = {'pom': maven_dir / f'jcodec-{version}.pom',
             'sources': maven_dir / f'jcodec-{version}-sources.jar',
             'binary': maven_dir / f'jcodec-{version}.jar'}
    if sha256(archive) != package['archive_sha256']:
        raise ValueError('JCodec 官方归档 SHA-256 不一致')
    for kind, path in paths.items():
        if sha256(path) != maven[kind]['sha256']:
            raise ValueError(f'JCodec Maven {kind} SHA-256 不一致')
    pom = paths['pom'].read_bytes()
    document = ET.fromstring(pom)
    ns = {'m': 'http://maven.apache.org/POM/4.0.0'}
    coordinates = ':'.join(document.findtext('m:' + name, namespaces=ns)
                           for name in ('groupId', 'artifactId', 'version'))
    if coordinates != maven['coordinates']:
        raise ValueError('JCodec 发布 POM 坐标不一致')
    with zipfile.ZipFile(paths['binary']) as binary:
        evidence = maven['revision_evidence']
        properties = dict(line.split('=', 1) for line in binary.read(evidence['entry']).decode().splitlines()
                          if '=' in line and not line.startswith('#'))
        if properties.get(evidence['property']) != evidence['value']:
            raise ValueError('JCodec 发布 JAR 构建 commit 不一致')
    with tarfile.open(archive) as tar, zipfile.ZipFile(paths['sources']) as sources:
        members = {m.name.split('/', 1)[1]: m for m in tar.getmembers() if m.isfile()}
        java = {n.removeprefix('src/main/java/'): m for n, m in members.items()
                if n.startswith('src/main/java/') and n.endswith('.java')}
        published = {n for n in sources.namelist() if n.endswith('.java')}
        if set(java) != published or len(published) != maven['java_source_count']:
            raise ValueError('JCodec 发布源码与官方 commit 的 Java 集合不一致')
        for name, member in java.items():
            if tar.extractfile(member).read() != sources.read(name):
                raise ValueError(f'JCodec 发布源码字节不一致：{name}')
        resources = [n for n in sources.namelist()
                     if not n.endswith(('/', '.java')) and not n.startswith('META-INF/')]
        for name in resources:
            candidates = [members[prefix + name] for prefix in ('src/main/java/', 'src/main/resources/')
                          if prefix + name in members]
            if len(candidates) != 1 or tar.extractfile(candidates[0]).read() != sources.read(name):
                raise ValueError(f'JCodec 发布资源字节不一致：{name}')
        for name in package['license_files']:
            local = root / 'licenses/media/upstream' / package['source_subdir'] / name
            if tar.extractfile(members[name]).read() != local.read_bytes():
                raise ValueError(f'JCodec 许可实体与官方归档不一致：{name}')
        upstream_pom = tar.extractfile(members['pom.xml']).read()
        expected_pom = upstream_pom.replace(
            f'<version>{maven["upstream_pom_version"]}</version>'.encode(),
            f'<version>{version}</version>'.encode(), 1)
        if pom != expected_pom or sources.read('META-INF/maven/org.jcodec/jcodec/pom.xml') != pom:
            raise ValueError('JCodec 上游与发布 POM 存在版本号之外的差异')
        for name in package['required_files']:
            if name not in members or not members[name].size:
                raise ValueError(f'JCodec 归档缺少必需文件：{name}')
        return {'java_source_count': len(java), 'resource_count': len(resources),
                'archive_file_count': len(members),
                'archive_sha256': sha256(archive), 'revision': package['revision'],
                'maven_coordinates': coordinates}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--archive', type=Path)
    parser.add_argument('--maven-dir', type=Path)
    parser.add_argument('--output', type=Path)
    args = parser.parse_args()
    if bool(args.archive) != bool(args.maven_dir):
        parser.error('--archive 和 --maven-dir 必须同时提供')
    lock = load_lock(DEFAULT_LOCK)
    package = validate_metadata(lock)
    result = {'lock_sha256': lock['_sha256'], 'metadata': 'passed'}
    if args.archive:
        result['release'] = verify_release(package, args.archive, args.maven_dir)
    if args.output:
        dump(args.output, result)
    print(json.dumps(result, ensure_ascii=False))


if __name__ == '__main__':
    main()
