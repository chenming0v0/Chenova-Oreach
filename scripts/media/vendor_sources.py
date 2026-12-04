# SPDX-License-Identifier: AGPL-3.0-only
"""按固定归档清单验证未修改的 Moonlight 源码、资源和许可证。"""
import hashlib
import json
from pathlib import Path, PurePosixPath
import re

CATALOG = 'scripts/media/moonlight-vendor-sources.json'
VENDOR_ROOTS = ('engine/client/android/vendor', 'engine/client/windows/vendor')
ANDROID_MANIFEST = 'engine/client/android/vendor/moonlight-android/manifest.json'
ANDROID_GPL_LICENSE = 'GPL-3.0-only'
ANDROID_JAVA = 'engine/client/android/java/io/github/chenming0v0/oreach/media/client/'
ANDROID_GPL_FILES = frozenset({
    'engine/client/android/native/audio_opus.cpp',
    ANDROID_JAVA + 'AudioOutput.java',
})
# 旧实现可在集成前仍存在，但不再要求保留这些删除目标。
ANDROID_OPTIONAL_GPL_FILES = frozenset({
    ANDROID_JAVA + 'AvcAccessUnit.java',
    ANDROID_JAVA + 'CodecDecoder.java',
    ANDROID_JAVA + 'CodecSelector.java',
    'engine/client/android/compat/com/limelight/nvstream/jni/MoonBridge.java',
})
WINDOWS_GPL_PREFIXES = ('engine/client/windows/native/', 'engine/client/windows/compat/')


class VendorSourceError(ValueError):
    """原始 vendor 实体与固定来源不一致。"""


def is_windows_compat_header(relative):
    return relative.startswith('engine/client/windows/compat/') and not PurePosixPath(relative).suffix


def _relative(value):
    if (not isinstance(value, str) or not value or '\\' in value or ':' in value
            or any(part in ('', '.', '..') for part in value.split('/'))):
        raise VendorSourceError(f'vendor 来源路径无效：{value}')
    return value


def _json(path):
    try:
        return json.loads(path.read_text(encoding='utf-8'))
    except (OSError, UnicodeError, json.JSONDecodeError) as error:
        raise VendorSourceError(f'vendor 来源 JSON 无法读取：{path.name}') from error


def _hash(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def load_catalog(root):
    catalog = _json(Path(root) / CATALOG)
    if not isinstance(catalog, dict) or catalog.get('schema') != 1:
        raise VendorSourceError('vendor 来源清单 schema 无效')
    components = catalog.get('components')
    if not isinstance(components, list) or not components:
        raise VendorSourceError('vendor 来源清单没有组件')
    identifiers, paths = set(), set()
    for component in components:
        if not isinstance(component, dict):
            raise VendorSourceError('vendor 来源组件格式无效')
        identifier = component.get('id')
        if not isinstance(identifier, str) or not identifier or identifier in identifiers:
            raise VendorSourceError('vendor 来源组件 ID 缺失或重复')
        identifiers.add(identifier)
        vendor_root = _relative(component.get('vendor_root'))
        if not any(vendor_root.startswith(parent + '/') for parent in VENDOR_ROOTS):
            raise VendorSourceError(f'vendor 来源目录越界：{vendor_root}')
        prefix = component.get('source_prefix')
        if prefix != '':
            _relative(prefix)
        revision = component.get('revision')
        repository = component.get('repository')
        if (not isinstance(revision, str) or not re.fullmatch(r'[0-9a-f]{40}', revision)
                or not isinstance(repository, str) or not repository.startswith('https://github.com/')
                or component.get('archive_url') != repository.replace('https://github.com/', 'https://codeload.github.com/') + '/tar.gz/' + revision
                or not re.fullmatch(r'[0-9a-f]{64}', str(component.get('archive_sha256', '')))):
            raise VendorSourceError(f'vendor 固定 revision/归档来源无效：{identifier}')
        if not isinstance(component.get('license'), str) or not component['license']:
            raise VendorSourceError(f'vendor 来源缺少许可角色：{identifier}')
        files, licenses = component.get('files'), component.get('license_files')
        if not isinstance(files, dict) or not files or not isinstance(licenses, list) or not licenses:
            raise VendorSourceError(f'vendor 来源缺少文件或 LICENSE 清单：{identifier}')
        for relative, digest in files.items():
            full_path = vendor_root + '/' + _relative(relative)
            if full_path in paths or not re.fullmatch(r'[0-9a-f]{64}', str(digest)):
                raise VendorSourceError(f'vendor 来源路径重复或 SHA-256 无效：{full_path}')
            paths.add(full_path)
        if any(license_path not in files for license_path in licenses):
            raise VendorSourceError(f'vendor LICENSE 未绑定文件摘要：{identifier}')
    return components


def _verify_metadata(root, components):
    android = next((item for item in components if item['id'] == 'moonlight-android'), None)
    if android:
        metadata = _json(root / ANDROID_MANIFEST)
        if not isinstance(metadata, dict):
            raise VendorSourceError('Android vendor manifest 格式无效')
        for key in ('repository', 'revision', 'archive_url', 'archive_sha256'):
            if metadata.get(key) != android[key]:
                raise VendorSourceError(f'Android vendor manifest {key} 与固定来源不一致')
        records = metadata.get('files')
        if (not isinstance(records, list)
                or any(not isinstance(item, dict) for item in records)
                or len(records) != len(android['files'])
                or {item.get('path'): item.get('sha256') for item in records} != android['files']):
            raise VendorSourceError('Android vendor manifest 文件摘要与固定来源不一致')
    qt = next((item for item in components if item['id'] == 'moonlight-qt'), None)
    if qt:
        metadata = _json(root / 'engine/client/windows/sources.json')
        if not isinstance(metadata, dict):
            raise VendorSourceError('Windows sources.json 格式无效')
        for field, identifier in (('upstream', 'moonlight-qt'), ('common_c', 'moonlight-common-c')):
            record = metadata.get(field)
            component = next(item for item in components if item['id'] == identifier)
            if not isinstance(record, dict):
                raise VendorSourceError(f'Windows 来源缺少 {field}')
            if field == 'upstream' and record.get('license') != component['license']:
                raise VendorSourceError('Windows upstream 许可与固定来源不一致')
            for key in ('repository', 'revision'):
                if record.get(key) != component[key]:
                    raise VendorSourceError(f'Windows {field} {key} 与固定来源不一致')
            expected = dict(component['files'])
            if field == 'upstream':
                embedded = next(item for item in components if item['id'] == 'moonlight-qt-h264bitstream')
                expected.update({embedded['source_prefix'] + '/' + name: digest
                                 for name, digest in embedded['files'].items()})
                if record.get('archive_sha256') != component['archive_sha256']:
                    raise VendorSourceError('Windows 归档摘要与固定来源不一致')
            if record.get('source_sha256') != expected:
                raise VendorSourceError(f'Windows {field} 文件摘要与固定来源不一致')


def verify_vendor_sources(root, tracked_paths=None):
    """仅整个平台尚未接入时允许缺省；出现 vendor 树就验证所有登记实体。"""
    root = Path(root)
    # 平台接线已存在时，不能把误删整个 vendor 树当作尚未接入。
    adoption_markers = ('engine/client/android/compat/com/limelight/nvstream/jni/MoonBridge.java',
                        'engine/client/windows/compat/Limelight.h')
    active_roots = [relative for relative, marker in zip(VENDOR_ROOTS, adoption_markers)
                    if (root / relative).exists() or (root / marker).is_file()]
    if tracked_paths is not None:
        active_roots = [relative for relative in VENDOR_ROOTS
                        if relative in active_roots
                        or any(path.startswith(relative + '/') for path in tracked_paths)]
    if not active_roots:
        return {'files': {}, 'components': []}
    components = [item for item in load_catalog(root)
                  if any(item['vendor_root'].startswith(parent + '/') for parent in active_roots)]
    expected, roles = {}, {}
    for component in components:
        for relative, digest in component['files'].items():
            full_path = component['vendor_root'] + '/' + relative
            expected[full_path] = digest
            roles[full_path] = component['license']
    metadata_paths = {ANDROID_MANIFEST} if VENDOR_ROOTS[0] in active_roots else set()
    # 本地 Git 属性仅控制逐字节保存；不作为上游源码豁免。
    for component in components:
        relative = component['vendor_root'] + '/.gitattributes'
        path = root / relative
        if path.is_file():
            rules = [line.strip() for line in path.read_text(encoding='utf-8').splitlines()
                     if line.strip() and not line.lstrip().startswith('#')]
            if rules not in (['* -text'], ['* -text whitespace=-blank-at-eol']):
                raise VendorSourceError(f'vendor Git 属性必须保持原始字节：{relative}')
            metadata_paths.add(relative)
    actual = set()
    for relative in active_roots:
        directory = root / relative
        if directory.is_symlink() or not directory.is_dir():
            raise VendorSourceError(f'vendor 来源目录无效：{relative}')
        for path in directory.rglob('*'):
            if path.is_symlink():
                raise VendorSourceError(f'vendor 不接受符号链接：{path.relative_to(root).as_posix()}')
            if path.is_file():
                actual.add(path.relative_to(root).as_posix())
    missing = (set(expected) | metadata_paths) - actual
    unlisted = actual - set(expected) - metadata_paths
    if missing or unlisted:
        details = []
        if missing:
            details.append('vendor 来源文件或 LICENSE 缺失：' + ', '.join(sorted(missing)))
        if unlisted:
            details.append('存在未登记 vendor 文件：' + ', '.join(sorted(unlisted)))
        raise VendorSourceError('\n'.join(details))
    if tracked_paths is not None:
        missing_tracked = (actual | {CATALOG}) - set(tracked_paths)
        if missing_tracked:
            raise VendorSourceError('vendor 来源文件未纳入 Git：' + ', '.join(sorted(missing_tracked)))
    for relative, expected_sha in sorted(expected.items()):
        if _hash(root / relative) != expected_sha:
            raise VendorSourceError(f'{relative}: vendor 字节 SHA-256 与固定来源不一致')
    _verify_metadata(root, components)
    return {'files': roles, 'components': components}


def assemble_vendor_sources(bundle):
    """验证源码包内已有的 engine 副本，输出来源账本和独立 SBOM 实体。"""
    bundle = Path(bundle)
    verified = verify_vendor_sources(bundle / 'oreach')
    ledger = {'schema': 1, 'catalog': 'oreach/' + CATALOG, 'components': verified['components']}
    (bundle / 'vendor-sources.json').write_text(
        json.dumps(ledger, ensure_ascii=False, indent=2) + '\n', encoding='utf-8', newline='\n')
    packages = []
    for component in verified['components']:
        packages.append({
            'SPDXID': 'SPDXRef-vendor-' + component['id'], 'name': component['id'],
            'versionInfo': component['revision'], 'downloadLocation': component['archive_url'],
            'filesAnalyzed': False, 'licenseDeclared': component['license'],
            'licenseConcluded': component['license'], 'copyrightText': 'NOASSERTION',
            'checksums': [{'algorithm': 'SHA256', 'checksumValue': component['archive_sha256']}],
            'sourceInfo': f'{component["repository"]}@{component["revision"]}; '
                          f'unchanged files and LICENSE entities: oreach/{component["vendor_root"]}; '
                          'archive SHA256 and per-file mapping: vendor-sources.json',
        })
    return packages
