# SPDX-License-Identifier: AGPL-3.0-only
"""JCodec 来源元数据与现有归档校验的纯文件夹具，不编译或运行媒体。"""
from copy import deepcopy
import json
from pathlib import Path
import shutil
import sys
import tempfile
import unittest

REPO = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(REPO / 'scripts/media'))
from archive_io import sha256
from jcodec_sources import validate_metadata
from package_sources import verify_patch_license_archive
from provenance import collect_licenses, spdx
from source_lock import DEFAULT_LOCK, GPL_PATCH_BINDINGS, dump, load_lock


class JCodecSourceTests(unittest.TestCase):
    def setUp(self):
        self.lock = load_lock()
        self.tmp = tempfile.TemporaryDirectory(prefix='jcodec-source-')
        self.addCleanup(self.tmp.cleanup)
        self.bundle = Path(self.tmp.name) / 'bundle'
        self.bundle.mkdir()

    def write_bundle(self):
        bundle = self.bundle
        for relative in ('upstreams.lock.json', 'oreach/third_party/media/upstreams.lock.json'):
            target = bundle / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(DEFAULT_LOCK, target)
        for relative in GPL_PATCH_BINDINGS:
            target = bundle / 'oreach' / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(REPO / relative, target)
        catalog = bundle / 'oreach/licenses/media/catalog.json'
        catalog.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(REPO / 'licenses/media/catalog.json', catalog)
        for package in self.lock['packages']:
            for name in package['license_files']:
                relative = Path(package['source_subdir']) / name
                source = REPO / 'licenses/media/upstream' / relative
                for prefix in ('upstream', 'oreach/licenses/media/upstream'):
                    dest = bundle / prefix / relative
                    dest.parent.mkdir(parents=True, exist_ok=True)
                    shutil.copy2(source, dest)
        collect_licenses(self.lock, bundle / 'upstream', bundle / 'licenses')
        return bundle

    def test_android_coordinates_and_license_metadata(self):
        package = validate_metadata(self.lock)
        self.assertEqual(package['maven']['coordinates'], 'org.jcodec:jcodec:0.2.5')
        self.assertEqual(len(self.lock['packages']), len(json.loads(
            (REPO / 'licenses/media/catalog.json').read_text(encoding='utf-8'))['packages']))

    def test_mismatched_android_version_is_rejected(self):
        lock = deepcopy(self.lock)
        next(p for p in lock['packages'] if p['id'] == 'jcodec')['version'] = '0.2.4'
        with self.assertRaisesRegex(ValueError, 'Maven 坐标'):
            validate_metadata(lock)

    def test_missing_apache_text_binding_is_rejected(self):
        lock = deepcopy(self.lock)
        next(p for p in lock['packages'] if p['id'] == 'jcodec')['license_text_refs'] = []
        with self.assertRaisesRegex(ValueError, 'Apache-2.0 完整正文'):
            validate_metadata(lock)

    def test_existing_archive_verifier_and_sbom_include_jcodec(self):
        verify_patch_license_archive(self.write_bundle(), self.lock)
        info = {'source_sha': '1' * 40, 'created_utc': '2026-12-01T00:00:00Z'}
        packages = spdx(self.lock, info)['packages']
        package = next(p for p in packages if p['SPDXID'] == 'SPDXRef-jcodec')
        self.assertEqual(package['licenseDeclared'], 'BSD-2-Clause AND Apache-2.0')
        source = next(p for p in self.lock['packages'] if p['id'] == 'jcodec')
        self.assertEqual(package['checksums'][0]['checksumValue'], source['archive_sha256'])

    def test_missing_jcodec_license_entity_is_rejected(self):
        bundle = self.write_bundle()
        (bundle / 'licenses/jcodec/LICENSE').unlink()
        with self.assertRaisesRegex(ValueError, '许可字节'):
            verify_patch_license_archive(bundle, self.lock)

    def test_missing_jcodec_package_in_catalog_is_rejected(self):
        bundle = self.write_bundle()
        path = bundle / 'oreach/licenses/media/catalog.json'
        catalog = json.loads(path.read_text(encoding='utf-8'))
        catalog['packages'] = [p for p in catalog['packages'] if p['id'] != 'jcodec']
        dump(path, catalog)
        with self.assertRaisesRegex(ValueError, 'package 集合'):
            verify_patch_license_archive(bundle, self.lock)

    def test_rehashed_apache_notice_cannot_replace_original(self):
        bundle = self.write_bundle()
        relative = 'jcodec/src/main/java/org/jcodec/common/Preconditions.java'
        for prefix in ('licenses', 'oreach/licenses/media/upstream'):
            (bundle / prefix / relative).write_bytes(b'changed declaration\n')
        catalog_path = bundle / 'oreach/licenses/media/catalog.json'
        index_path = bundle / 'licenses/index.json'
        catalog = json.loads(catalog_path.read_text(encoding='utf-8'))
        index = json.loads(index_path.read_text(encoding='utf-8'))
        for records in (catalog['packages'], index):
            entity = next(p for p in records if p['id'] == 'jcodec')
            next(f for f in entity['files'] if f['path'] == relative)['sha256'] = sha256(
                bundle / 'licenses' / relative)
        dump(catalog_path, catalog)
        dump(index_path, index)
        with self.assertRaisesRegex(ValueError, '已验证来源'):
            verify_patch_license_archive(bundle, self.lock)


if __name__ == '__main__':
    unittest.main()
