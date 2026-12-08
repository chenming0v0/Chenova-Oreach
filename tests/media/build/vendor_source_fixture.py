# SPDX-License-Identifier: AGPL-3.0-only
"""两个 SPDX 扫描器共用的上游文件夹具和失败场景。"""
import json
from pathlib import Path
import shutil
import tempfile

from vendor_sources import ANDROID_MANIFEST, CATALOG, assemble_vendor_sources

VENDOR_ROOT = 'engine/client/android/vendor/moonlight-android'
VENDOR_SOURCE = VENDOR_ROOT + '/app/src/main/java/com/limelight/LimeLog.java'
VENDOR_LICENSE = VENDOR_ROOT + '/LICENSE.txt'
WINDOWS_COMPAT = 'engine/client/windows/compat/QString'
ANDROID_COMPAT = 'engine/client/android/compat/com/limelight/BuildConfig.java'
MOONBRIDGE = 'engine/client/android/compat/com/limelight/nvstream/jni/MoonBridge.java'


def write_vendor_fixture(root):
    """保留无 SPDX 的版权头，并为临时目录登记文件大小。"""
    files = {
        'app/src/main/java/com/limelight/LimeLog.java':
            b'/* Copyright (C) Moonlight contributors. See LICENSE.txt. */\npackage com.limelight;\n',
        'LICENSE.txt': b'GNU GENERAL PUBLIC LICENSE\nVersion 3, 29 June 2007\nfixture license\n',
    }
    sizes = {}
    created = set()
    for relative, data in files.items():
        path = root / VENDOR_ROOT / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)
        created.add(path.relative_to(root).as_posix())
        sizes[relative] = len(data)
    component = {
        'id': 'moonlight-android',
        'repository': 'https://github.com/moonlight-stream/moonlight-android',
        'revision': 'b48494cb96bff23d8886c4775cc4f39a1075495d',
        'archive_url': 'https://codeload.github.com/moonlight-stream/moonlight-android/tar.gz/b48494cb96bff23d8886c4775cc4f39a1075495d',
        'vendor_root': VENDOR_ROOT, 'source_prefix': '', 'license': 'GPL-3.0-only',
        'license_files': ['LICENSE.txt'], 'files': sizes,
        'local_changes': {'app/src/main/java/com/limelight/LimeLog.java': '测试用本地输出扩展'},
    }
    metadata = {key: component[key] for key in ('repository', 'revision', 'archive_url')}
    metadata['files'] = [{'path': path, 'bytes': size} for path, size in sizes.items()]
    for record in metadata['files']:
        if record['path'] in component['local_changes']:
            record['local_changes'] = component['local_changes'][record['path']]
    for relative, data in ((CATALOG, {'schema': 1, 'components': [component]}), (ANDROID_MANIFEST, metadata)):
        path = root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(data, indent=2) + '\n', encoding='utf-8', newline='\n')
        created.add(relative)
    return created


def write_windows_vendor_fixture(root):
    components = []
    created = set()
    for identifier, repository, prefix, source_name, license_expression in (
            ('moonlight-qt', 'moonlight-qt', '', 'app/streaming/video/ffmpeg.cpp', 'GPL-3.0-only'),
            ('moonlight-qt-h264bitstream', 'moonlight-qt', 'h264bitstream', 'h264_stream.c', 'LGPL-2.1-or-later'),
            ('moonlight-common-c', 'moonlight-common-c', '', 'src/Limelight.h', 'GPL-3.0-only')):
        vendor_root = 'engine/client/windows/vendor/' + repository + ('/' + prefix if prefix else '')
        files = {source_name: b'/* Original upstream copyright header. */\n',
                 'LICENSE': b'Original fixture license body\n'}
        sizes = {}
        for relative, data in files.items():
            path = root / vendor_root / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)
            sizes[relative] = len(data)
            created.add(path.relative_to(root).as_posix())
        components.append({
            'id': identifier, 'repository': 'https://github.com/moonlight-stream/' + repository,
            'revision': 'c' * 40,
            'archive_url': 'https://codeload.github.com/moonlight-stream/' + repository + '/tar.gz/' + 'c' * 40,
            'vendor_root': vendor_root, 'source_prefix': prefix,
            'license': license_expression, 'license_files': ['LICENSE'], 'files': sizes,
        })
    catalog_path = root / CATALOG
    catalog = json.loads(catalog_path.read_text(encoding='utf-8'))
    catalog['components'].extend(components)
    catalog_path.write_text(json.dumps(catalog), encoding='utf-8', newline='\n')
    qt, embedded, common = components
    metadata = {'upstream': {key: qt[key] for key in ('repository', 'revision', 'license')},
                'common_c': {key: common[key] for key in ('repository', 'revision')}}
    metadata['upstream']['source_sha256'] = {name: 'legacy-metadata' for name in qt['files']}
    metadata['upstream']['source_sha256'].update({'h264bitstream/' + name: 'legacy-metadata' for name in embedded['files']})
    metadata['common_c']['source_sha256'] = {name: 'legacy-metadata' for name in common['files']}
    path = root / 'engine/client/windows/sources.json'
    path.write_text(json.dumps(metadata), encoding='utf-8', newline='\n')
    created.add(path.relative_to(root).as_posix())
    return created


class VendorChecks:
    """由现有测试类提供 scan、write、scan_error 和临时 root。"""
    def add_vendor(self):
        paths = write_vendor_fixture(self.root)
        if hasattr(self, 'tracked'):
            self.tracked.update(paths)

    def test_original_vendor_header_is_accepted(self):
        self.add_vendor()
        self.assertNotIn(b'SPDX', (self.root / VENDOR_SOURCE).read_bytes())
        self.scan()

    def test_changed_vendor_bytes_fail(self):
        self.add_vendor()
        path = self.root / VENDOR_SOURCE
        path.write_bytes(path.read_bytes() + b'// changed\n')
        with self.assertRaisesRegex(self.scan_error, 'vendor 文件大小'):
            self.scan()

    def test_unlisted_vendor_with_valid_spdx_still_fails(self):
        self.add_vendor()
        self.write(VENDOR_ROOT + '/Unexpected.java', '// SPDX-License-Identifier: AGPL-3.0-only\n')
        with self.assertRaisesRegex(self.scan_error, '未登记 vendor'):
            self.scan()

    def test_unlisted_vendor_resource_fails(self):
        self.add_vendor()
        self.write(VENDOR_ROOT + '/unexpected.fxc', 'shader bytes')
        with self.assertRaisesRegex(self.scan_error, '未登记 vendor'):
            self.scan()

    def test_missing_vendor_license_fails(self):
        self.add_vendor()
        (self.root / VENDOR_LICENSE).unlink()
        with self.assertRaisesRegex(self.scan_error, 'LICENSE 缺失'):
            self.scan()

    def test_changed_vendor_license_fails(self):
        self.add_vendor()
        (self.root / VENDOR_LICENSE).write_bytes(b'replaced license')
        with self.assertRaisesRegex(self.scan_error, 'vendor 文件大小'):
            self.scan()

    def test_removed_vendor_tree_with_live_adapter_fails(self):
        self.add_vendor()
        self.write(MOONBRIDGE, '// SPDX-License-Identifier: GPL-3.0-only\n')
        directory = self.root / 'engine/client/android/vendor'
        directory.rename(self.root / 'removed-vendor-fixture')
        with self.assertRaisesRegex(self.scan_error, 'vendor 来源目录无效'):
            self.scan()

    def test_vendor_revision_mismatch_fails(self):
        self.add_vendor()
        path = self.root / ANDROID_MANIFEST
        metadata = json.loads(path.read_text(encoding='utf-8'))
        metadata['revision'] = 'a' * 40
        path.write_text(json.dumps(metadata), encoding='utf-8', newline='\n')
        with self.assertRaisesRegex(self.scan_error, 'revision 与固定来源不一致'):
            self.scan()

    def test_vendor_does_not_exempt_unmarked_own_glue(self):
        self.add_vendor()
        self.write(ANDROID_COMPAT, 'package com.limelight;\n')
        with self.assertRaisesRegex(self.scan_error, 'BuildConfig.java.*SPDX'):
            self.scan()

    def test_new_compat_roles_and_extensionless_headers(self):
        self.add_vendor()
        self.write(ANDROID_COMPAT, '// SPDX-License-Identifier: AGPL-3.0-only\n')
        self.write(MOONBRIDGE, '// SPDX-License-Identifier: GPL-3.0-only\n')
        self.write(WINDOWS_COMPAT, '// SPDX-License-Identifier: GPL-3.0-only\n')
        self.scan()
        self.write(WINDOWS_COMPAT, '// SPDX-License-Identifier: AGPL-3.0-only\n')
        with self.assertRaisesRegex(self.scan_error, 'QString.*SPDX'):
            self.scan()

    def test_deleted_old_android_decoders_are_not_required(self):
        self.add_vendor()
        for name in ('AvcAccessUnit.java', 'CodecDecoder.java', 'CodecSelector.java'):
            relative = 'engine/client/android/java/io/github/chenming0v0/oreach/media/client/' + name
            (self.root / relative).unlink(missing_ok=True)
            if hasattr(self, 'tracked'):
                self.tracked.discard(relative)
        self.scan()

    def test_windows_vendor_and_embedded_license_are_verified(self):
        self.add_vendor()
        paths = write_windows_vendor_fixture(self.root)
        if hasattr(self, 'tracked'):
            self.tracked.update(paths)
        self.scan()
        metadata_path = self.root / 'engine/client/windows/sources.json'
        original = metadata_path.read_bytes()
        for field in ('upstream', 'common_c'):
            with self.subTest(field=field):
                metadata = json.loads(original)
                metadata[field]['revision'] = 'f' * 40
                metadata_path.write_text(json.dumps(metadata), encoding='utf-8', newline='\n')
                with self.assertRaisesRegex(self.scan_error, 'revision 与固定来源不一致'):
                    self.scan()
                metadata_path.write_bytes(original)
        (self.root / 'engine/client/windows/vendor/moonlight-qt/h264bitstream/LICENSE').unlink()
        with self.assertRaisesRegex(self.scan_error, 'LICENSE 缺失'):
            self.scan()

    def test_vendor_archive_assembly_preserves_bytes_and_source_entities(self):
        self.add_vendor()
        with tempfile.TemporaryDirectory(prefix='oreach-vendor-archive-') as temp:
            bundle = Path(temp)
            shutil.copytree(self.root, bundle / 'oreach')
            packages = assemble_vendor_sources(bundle)
            ledger = json.loads((bundle / 'vendor-sources.json').read_text(encoding='utf-8'))
            component = ledger['components'][0]
            self.assertEqual(packages[0]['versionInfo'], component['revision'])
            self.assertEqual(component['files']['LICENSE.txt'], (self.root / VENDOR_LICENSE).stat().st_size)
            self.assertNotIn('checksums', packages[0])
            self.assertEqual(component['local_changes']['app/src/main/java/com/limelight/LimeLog.java'],
                             '测试用本地输出扩展')
            self.assertEqual(packages[0]['licenseDeclared'], 'GPL-3.0-only')
            self.assertEqual((bundle / 'oreach' / VENDOR_SOURCE).read_bytes(), (self.root / VENDOR_SOURCE).read_bytes())
            (bundle / 'oreach' / VENDOR_LICENSE).unlink()
            self.assertEqual(packages, assemble_vendor_sources(bundle))
