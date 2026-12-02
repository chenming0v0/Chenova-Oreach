# SPDX-License-Identifier: AGPL-3.0-only
"""任务60云端回归；本机仅静态读取此文件，不运行测试。"""
from copy import deepcopy
import json
import os
from pathlib import Path
import shutil
import sys
import tempfile
import unittest
import zipfile
from unittest import mock

REPO = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(REPO / 'scripts/media'))
sys.path.insert(0, str(REPO / 'tests/media/protocol'))
sys.path.insert(0, str(REPO / 'engine/host/android'))
from archive_io import sha256
from cloud_audio import analyze
from provenance import checksum_directory, collect_licenses
import source_lock as media_source_lock
from package_sources import verify_patch_license_archive
from prepare_sources import apply as apply_protocol_patch
import stage_upstream as android_stage_upstream
from source_lock import GPL_PATCH_BINDINGS, load_lock
from windows_dependencies import first_value, read_desc
from prepare_interactive import extract, verify


class IntegrationTests(unittest.TestCase):
    def _write_lock_fixture(self, root, mutate_record=None, mutate_patch=None):
        root = Path(root)
        lock_path = REPO / 'third_party/media/upstreams.lock.json'
        data = json.loads(lock_path.read_text(encoding='utf-8'))
        data['integration_files'] = [deepcopy(record) for record in data['integration_files']
                                     if record['path'] in GPL_PATCH_BINDINGS]
        for record in data['integration_files']:
            patch = root / record['path']
            patch.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(REPO / record['path'], patch)
            if mutate_patch:
                mutate_patch(record['path'], patch)
            if mutate_record:
                mutate_record(record)
        path = root / 'upstreams.lock.json'
        path.write_text(json.dumps(data, ensure_ascii=False, indent=2) + '\n', encoding='utf-8', newline='\n')
        return path

    def _assert_catalog_matches_lock(self, catalog, lock, file_overrides=None):
        lock_packages = {package['id']: package for package in lock['packages']}
        catalog_ids = [package['id'] for package in catalog['packages']]
        self.assertEqual(len(catalog_ids), len(set(catalog_ids)), 'catalog 包 ID 重复')
        self.assertEqual(set(catalog_ids), set(lock_packages))
        self.assertEqual(catalog['lock_sha256'], lock['_sha256'])
        catalog_packages = {package['id']: package for package in catalog['packages']}
        upstream_root = REPO / 'licenses/media/upstream'
        file_overrides = file_overrides or {}

        for package_id, package in lock_packages.items():
            entry = catalog_packages[package_id]
            self.assertEqual(entry['license'], package['license'], package_id)
            self.assertEqual(entry['revision'], package['revision'], package_id)
            expected_paths = [f"{package['source_subdir']}/{relative}"
                              for relative in package['license_files']]
            actual_paths = [item['path'] for item in entry['files']]
            self.assertEqual(len(actual_paths), len(set(actual_paths)), package_id)
            self.assertEqual(len(actual_paths), len(expected_paths), package_id)
            self.assertEqual(set(actual_paths), set(expected_paths), package_id)

            for item in entry['files']:
                path = file_overrides.get(item['path'], upstream_root / item['path'])
                self.assertTrue(path.is_file(), item['path'])
                self.assertEqual(item['sha256'], sha256(path), item['path'])

    def _write_archive_fixture(self, bundle):
        bundle = Path(bundle)
        lock = load_lock()
        source_lock = REPO / 'third_party/media/upstreams.lock.json'
        shutil.copy2(source_lock, bundle / 'upstreams.lock.json')
        duplicate = bundle / 'oreach/third_party/media/upstreams.lock.json'
        duplicate.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(source_lock, duplicate)
        for relative in GPL_PATCH_BINDINGS:
            destination = bundle / 'oreach' / relative
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(REPO / relative, destination)

        catalog_assets = bundle / 'oreach/licenses/media'
        catalog_assets.mkdir(parents=True, exist_ok=True)
        shutil.copy2(REPO / 'licenses/media/catalog.json', catalog_assets / 'catalog.json')
        sources = bundle.parent / 'license-source-fixture'
        for package in lock['packages']:
            for relative in package['license_files']:
                source = (REPO / 'licenses/media/upstream' / package['source_subdir'] / relative)
                destination = sources / package['source_subdir'] / relative
                destination.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(source, destination)
                verified_source_copy = bundle / 'upstream' / package['source_subdir'] / relative
                verified_source_copy.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(destination, verified_source_copy)
                catalog_copy = catalog_assets / 'upstream' / package['source_subdir'] / relative
                catalog_copy.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(source, catalog_copy)
        collect_licenses(lock, sources, bundle / 'licenses')
        return lock

    def test_real_pacman_empty_url_regression(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'desc'
            path.write_text('%NAME%\nmingw-w64-ucrt-x86_64-example\n\n%URL%\n\n%LICENSE%\nMIT\n\n%BASE%\n\n', encoding='utf-8')
            data = read_desc(path)
            self.assertEqual(data['URL'], [])
            self.assertEqual(first_value(data, 'URL', 'NOASSERTION'), 'NOASSERTION')
            self.assertEqual(first_value(data, 'BASE', 'actual-base'), 'actual-base')
            self.assertEqual(data['LICENSE'], ['MIT'])
            self.assertEqual(first_value({'URL': ['https://example.test']}, 'URL', 'NOASSERTION'), 'https://example.test')
            self.assertEqual(first_value({}, 'URL', 'NOASSERTION'), 'NOASSERTION')

    def test_integrated_patch_hashes_and_nonoverlap(self):
        lock = load_lock()
        sun = next(p for p in lock['packages'] if p['id'] == 'sunshine')
        paths = []
        for record in sun['patch_series']:
            patch = REPO / record['path']
            self.assertEqual(sha256(patch), record['sha256'])
            paths.append({line[6:] for line in patch.read_text(encoding='utf-8').splitlines() if line.startswith('+++ b/')})
        self.assertEqual(len(paths), 2)
        self.assertFalse(paths[0] & paths[1])
        self.assertTrue(any(p['id'] == 'nlohmann-json' for p in lock['packages']))

    def test_gpl_patch_lock_binds_license_component_revision_and_hash(self):
        lock = load_lock()
        records = {record['path']: record for record in lock['integration_files']
                   if record['path'] in GPL_PATCH_BINDINGS}
        self.assertEqual(set(records), set(GPL_PATCH_BINDINGS))
        packages = {package['id']: package for package in lock['packages']}
        for relative, binding in GPL_PATCH_BINDINGS.items():
            record = records[relative]
            package = packages[binding['component']]
            self.assertEqual(record['target'], binding['target'])
            self.assertEqual(record['component'], package['id'])
            self.assertEqual(record['source_revision'], package['revision'])
            self.assertEqual(record['license'], 'GPL-3.0-only')
            self.assertEqual(record['source_license'], package['license'])
            self.assertEqual(record['sha256'], sha256(REPO / relative))
            self.assertEqual((REPO / relative).read_bytes().splitlines()[0],
                             b'# SPDX-License-Identifier: GPL-3.0-only')

    def test_gpl_patch_lock_fixtures_reject_license_source_and_hash_drift(self):
        cases = [
            ('missing patch license', lambda record: record.pop('license')),
            ('wrong patch license', lambda record: record.update(license='GPL-3.0-or-later')),
            ('wrong component', lambda record: record.update(component='sunshine')),
            ('wrong revision', lambda record: record.update(source_revision='0' * 40)),
            ('wrong source license', lambda record: record.update(source_license='GPL-3.0-only')),
            ('wrong target', lambda record: record.update(target='sources/sunshine')),
            ('wrong locked hash', lambda record: record.update(sha256='0' * 64)),
        ]
        for label, mutate_record in cases:
            with self.subTest(case=label), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                path = self._write_lock_fixture(root, mutate_record=mutate_record)
                with mock.patch.object(media_source_lock, 'REPO', root):
                    with self.assertRaises(ValueError):
                        media_source_lock.load_lock(path)
        for label, mutate_patch in [
            ('changed patch bytes', lambda _relative, patch: patch.write_bytes(patch.read_bytes() + b'changed\n')),
            ('wrong SPDX header', lambda _relative, patch: patch.write_bytes(
                patch.read_bytes().replace(b'GPL-3.0-only', b'GPL-3.0-or-later', 1))),
        ]:
            with self.subTest(case=label), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                path = self._write_lock_fixture(root, mutate_patch=mutate_patch)
                with mock.patch.object(media_source_lock, 'REPO', root):
                    with self.assertRaises(ValueError):
                        media_source_lock.load_lock(path)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            path = self._write_lock_fixture(root)
            with mock.patch.object(media_source_lock, 'REPO', root):
                loaded = media_source_lock.load_lock(path)
                self.assertEqual(set(record['path'] for record in loaded['integration_files']),
                                 set(GPL_PATCH_BINDINGS))

    def test_gpl_patch_spdx_preamble_applies_in_protocol_and_android_preparers(self):
        patch_bytes = (b'# SPDX-License-Identifier: GPL-3.0-only\n'
                       b'--- a/src/sample.txt\n+++ b/src/sample.txt\n'
                       b'@@ -1 +1 @@\n-before\n+after\n')
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            target = root / 'src/sample.txt'
            target.parent.mkdir(parents=True)
            target.write_bytes(b'before\n')
            patch = root / 'moonlight.patch'
            patch.write_bytes(patch_bytes)
            apply_protocol_patch(root, patch)
            self.assertEqual(target.read_bytes(), b'after\n')
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / 'source'
            (source / 'src').mkdir(parents=True)
            (source / 'src/sample.txt').write_bytes(b'before\n')
            (source / 'LICENSE').write_text('fixture', encoding='utf-8')
            patches = root / 'patches'
            patches.mkdir()
            (patches / 'series').write_text('0001.patch\n', encoding='utf-8')
            (patches / '0001.patch').write_bytes(patch_bytes)
            output = root / 'output'
            manifest = {'normalized_lf_sha256': {}, 'revision': 'fixture'}
            with mock.patch.object(android_stage_upstream.json, 'loads', return_value=manifest):
                android_stage_upstream.stage(source, output, patches)
            self.assertEqual((output / 'src/sample.txt').read_bytes(), b'after\n')

    def test_source_archive_contains_locked_patches_and_gpl_text(self):
        with tempfile.TemporaryDirectory() as directory:
            bundle = Path(directory) / 'bundle'
            bundle.mkdir()
            lock = self._write_archive_fixture(bundle)
            verify_patch_license_archive(bundle, lock)
            self.assertEqual(sha256(bundle / 'upstreams.lock.json'), lock['_sha256'])
            for relative in GPL_PATCH_BINDINGS:
                self.assertEqual(sha256(bundle / 'oreach' / relative),
                                 next(item['sha256'] for item in lock['integration_files'] if item['path'] == relative))

            catalog = json.loads((bundle / 'oreach/licenses/media/catalog.json').read_text(encoding='utf-8'))
            self._assert_catalog_matches_lock(catalog, lock)
            self.assertEqual(len(catalog['packages']), 36)
            self.assertEqual(sum(len(package['files']) for package in catalog['packages']), 78)
            self.assertEqual(sum(len(package['files']) for package in catalog['packages']
                                 if package['id'].startswith('nv-codec-')), 20)
            catalog_packages = {entry['id']: entry for entry in catalog['packages']}
            index = json.loads((bundle / 'licenses/index.json').read_text(encoding='utf-8'))
            index_ids = [entry['id'] for entry in index]
            self.assertEqual(len(index_ids), len(set(index_ids)))
            self.assertEqual(set(index_ids), {package['id'] for package in lock['packages']})

            for package in lock['packages']:
                entity = next(entry for entry in index if entry['id'] == package['id'])
                self.assertEqual(entity['license'], package['license'])
                self.assertEqual(entity['revision'], package['revision'])
                catalog_entry = catalog_packages[package['id']]
                expected_files = {
                    f"{package['id']}/{relative}": next(
                        item['sha256'] for item in catalog_entry['files']
                        if item['path'] == f"{package['source_subdir']}/{relative}")
                    for relative in package['license_files']
                }
                actual_files = {item['path']: item['sha256'] for item in entity['files']}
                self.assertEqual(len(actual_files), len(entity['files']), package['id'])
                self.assertEqual(actual_files, expected_files, package['id'])
                for item in entity['files']:
                    self.assertEqual(sha256(bundle / 'licenses' / item['path']), item['sha256'])

    def test_source_archive_rejects_catalog_index_metadata_and_path_drift(self):
        def package(document, package_id):
            records = document['packages'] if isinstance(document, dict) else document
            return next(item for item in records if item['id'] == package_id)

        cases = [
            ('catalog package id', 'catalog', lambda document: package(document, 'nv-codec-11').update(
                id='catalog-only')),
            ('catalog package missing', 'catalog', lambda document: document['packages'].pop()),
            ('catalog license', 'catalog', lambda document: package(document, 'nv-codec-11').update(
                license='AGPL-3.0-only')),
            ('catalog revision', 'catalog', lambda document: package(document, 'nv-codec-11').update(
                revision='0' * 40)),
            ('catalog path', 'catalog', lambda document: package(document, 'nv-codec-11')['files'][0].update(
                path='catalog-only/LICENSE')),
            ('catalog noncanonical path', 'catalog', lambda document: package(document, 'nv-codec-11')['files'][0].update(
                path=package(document, 'nv-codec-11')['files'][0]['path'] + '/')),
            ('catalog sha', 'catalog', lambda document: package(document, 'nv-codec-11')['files'][0].update(
                sha256='0' * 64)),
            ('index package id', 'index', lambda document: package(document, 'nv-codec-11').update(
                id='index-only')),
            ('index package missing', 'index', lambda document: document.pop()),
            ('index license', 'index', lambda document: package(document, 'nv-codec-11').update(
                license='AGPL-3.0-only')),
            ('index revision', 'index', lambda document: package(document, 'nv-codec-11').update(
                revision='0' * 40)),
            ('index path', 'index', lambda document: package(document, 'nv-codec-11')['files'][0].update(
                path='nv-codec-11/catalog-only/LICENSE')),
            ('index sha', 'index', lambda document: package(document, 'nv-codec-11')['files'][0].update(
                sha256='0' * 64)),
        ]
        with tempfile.TemporaryDirectory() as directory:
            bundle = Path(directory) / 'bundle'
            bundle.mkdir()
            lock = self._write_archive_fixture(bundle)
            paths = {
                'catalog': bundle / 'oreach/licenses/media/catalog.json',
                'index': bundle / 'licenses/index.json',
            }
            originals = {name: path.read_bytes() for name, path in paths.items()}
            for label, name, mutate in cases:
                with self.subTest(case=label):
                    document = json.loads(originals[name].decode('utf-8'))
                    mutate(document)
                    paths[name].write_text(json.dumps(document, ensure_ascii=False, indent=2) + '\n',
                                           encoding='utf-8', newline='\n')
                    try:
                        with self.assertRaises(ValueError):
                            verify_patch_license_archive(bundle, lock)
                    finally:
                        paths[name].write_bytes(originals[name])

    def test_source_archive_rejects_catalog_bytes_drift_with_recomputed_sha(self):
        with tempfile.TemporaryDirectory() as directory:
            bundle = Path(directory) / 'bundle'
            bundle.mkdir()
            lock = self._write_archive_fixture(bundle)
            catalog_path = bundle / 'oreach/licenses/media/catalog.json'
            catalog = json.loads(catalog_path.read_text(encoding='utf-8'))
            package = next(item for item in catalog['packages'] if item['id'] == 'nv-codec-11')
            catalog_file = package['files'][0]
            catalog_material = bundle / 'oreach/licenses/media/upstream' / catalog_file['path']
            index_path = bundle / 'licenses/index.json'
            index = json.loads(index_path.read_text(encoding='utf-8'))
            index_entity = next(item for item in index if item['id'] == 'nv-codec-11')
            index_relative = 'nv-codec-11/' + catalog_file['path'].split('/', 1)[1]
            index_file = next(item for item in index_entity['files'] if item['path'] == index_relative)
            source_sha = index_file['sha256']

            catalog_material.write_bytes(catalog_material.read_bytes() + b'catalog-side fixture drift\n')
            catalog_file['sha256'] = sha256(catalog_material)
            catalog_path.write_text(json.dumps(catalog, ensure_ascii=False, indent=2) + '\n',
                                    encoding='utf-8', newline='\n')

            self.assertEqual(index_file['sha256'], source_sha)
            self.assertEqual(sha256(bundle / 'licenses' / index_relative), source_sha)
            self.assertNotEqual(catalog_file['sha256'], source_sha)
            with self.assertRaisesRegex(ValueError, 'SHA-256'):
                verify_patch_license_archive(bundle, lock)

    def test_source_archive_rejects_catalog_and_index_drift_from_verified_source(self):
        with tempfile.TemporaryDirectory() as directory:
            bundle = Path(directory) / 'bundle'
            bundle.mkdir()
            lock = self._write_archive_fixture(bundle)
            catalog_path = bundle / 'oreach/licenses/media/catalog.json'
            catalog = json.loads(catalog_path.read_text(encoding='utf-8'))
            package = next(item for item in catalog['packages'] if item['id'] == 'nv-codec-11')
            catalog_file = package['files'][0]
            catalog_material = bundle / 'oreach/licenses/media/upstream' / catalog_file['path']
            catalog_material.write_bytes(catalog_material.read_bytes() + b'synchronized fixture drift\n')
            changed_sha = sha256(catalog_material)
            catalog_file['sha256'] = changed_sha
            catalog_path.write_text(json.dumps(catalog, ensure_ascii=False, indent=2) + '\n',
                                    encoding='utf-8', newline='\n')

            index_relative = 'nv-codec-11/' + catalog_file['path'].split('/', 1)[1]
            index_path = bundle / 'licenses/index.json'
            index = json.loads(index_path.read_text(encoding='utf-8'))
            index_entity = next(item for item in index if item['id'] == 'nv-codec-11')
            index_file = next(item for item in index_entity['files'] if item['path'] == index_relative)
            original_sha = index_file['sha256']
            index_file['sha256'] = changed_sha
            index_path.write_text(json.dumps(index, ensure_ascii=False, indent=2) + '\n',
                                  encoding='utf-8', newline='\n')
            index_material = bundle / 'licenses' / index_relative
            index_material.write_bytes(catalog_material.read_bytes())

            verified_source = bundle / 'upstream' / catalog_file['path']
            self.assertEqual(sha256(verified_source), original_sha)
            self.assertEqual(sha256(catalog_material), changed_sha)
            self.assertEqual(sha256(index_material), changed_sha)
            with self.assertRaisesRegex(ValueError, '已验证来源'):
                verify_patch_license_archive(bundle, lock)

    def test_source_archive_license_material_validation_rejects_missing_files(self):
        for case in ('lock', 'patch', 'gpl_text'):
            with self.subTest(case=case), tempfile.TemporaryDirectory() as directory:
                bundle = Path(directory) / 'bundle'
                bundle.mkdir()
                lock = self._write_archive_fixture(bundle)
                if case == 'lock':
                    (bundle / 'upstreams.lock.json').unlink()
                elif case == 'patch':
                    relative = next(iter(GPL_PATCH_BINDINGS))
                    with (bundle / 'oreach' / relative).open('ab') as output:
                        output.write(b'changed\n')
                else:
                    component = 'moonlight-embedded'
                    package = next(item for item in lock['packages'] if item['id'] == component)
                    (bundle / 'licenses' / component / package['license_files'][0]).unlink()
                with self.assertRaises(ValueError):
                    verify_patch_license_archive(bundle, lock)

    def test_shared_runtime_verifier_rejects_modified_binary_and_wrong_run(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            info = {'status': 'built', 'source_sha': '1' * 40, 'run_id': '12', 'run_attempt': '1', 'lock_sha256': load_lock()['_sha256']}
            (root / 'BUILD-INFO.json').write_text(json.dumps(info), encoding='utf-8')
            (root / 'library.dll').write_bytes(b'archive-fixture-not-executable')
            checksum_directory(root)
            with mock.patch.dict(os.environ, GITHUB_SHA=info['source_sha'], GITHUB_RUN_ID='12', GITHUB_RUN_ATTEMPT='1'):
                verify(root)
                with mock.patch.dict(os.environ, GITHUB_RUN_ID='13'):
                    with self.assertRaises(ValueError):
                        verify(root)
                (root / 'library.dll').write_bytes(b'modified')
                with self.assertRaises(ValueError):
                    verify(root)

    def test_interactive_bundle_requires_the_built_component(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            archive = root / 'component.zip'
            for index, (stage, status) in enumerate((('windows-native-clients', 'built'),
                                                      ('windows-sunshine', 'built'),
                                                      ('windows-native-clients', 'running'))):
                with zipfile.ZipFile(archive, 'w') as fixture:
                    fixture.writestr('BUILD-INFO.json', json.dumps(dict(stage=stage, status=status)))
                output = root / str(index)
                if index == 0:
                    extract(archive, output, stage='windows-native-clients')
                    self.assertTrue((output / 'BUILD-INFO.json').is_file())
                else:
                    with self.subTest(stage=stage, status=status), self.assertRaisesRegex(ValueError, '构建状态'):
                        extract(archive, output, stage='windows-native-clients')

    def test_silent_audio_is_never_accepted(self):
        with self.assertRaises(ValueError):
            analyze([0.0] * 96000, 587, 48000)
        with self.assertRaises(ValueError):
            analyze([], 587, 48000)

    def test_source_catalog_matches_current_lock(self):
        lock = load_lock()
        catalog = json.loads((REPO / 'licenses/media/catalog.json').read_text(encoding='utf-8'))
        self._assert_catalog_matches_lock(catalog, lock)
        self.assertEqual(len(lock['packages']), 36)
        self.assertEqual(sum(len(package['license_files']) for package in lock['packages']), 78)
        self.assertEqual(sum(len(package['license_files']) for package in lock['packages']
                             if package['id'].startswith('nv-codec-')), 20)

    def test_source_catalog_fixtures_reject_package_and_file_drift(self):
        lock = load_lock()
        catalog = json.loads((REPO / 'licenses/media/catalog.json').read_text(encoding='utf-8'))

        def entry_for(document, package_id):
            return next(entry for entry in document['packages'] if entry['id'] == package_id)

        other_package_file = deepcopy(entry_for(catalog, 'nv-codec-12')['files'][0])
        cases = [
            ('wrong license', lambda document: entry_for(document, 'nv-codec-11').update(license='AGPL-3.0-only')),
            ('wrong revision', lambda document: entry_for(document, 'nv-codec-11').update(revision='0' * 40)),
            ('missing package', lambda document: document['packages'].pop(0)),
            ('unexpected package id', lambda document: entry_for(document, 'nv-codec-11').update(id='catalog-only')),
            ('extra package', lambda document: document['packages'].append(
                dict(deepcopy(entry_for(document, 'nv-codec-11')), id='catalog-only'))),
            ('duplicate package', lambda document: document['packages'].append(
                deepcopy(entry_for(document, 'nv-codec-11')))),
            ('missing license file', lambda document: entry_for(document, 'nv-codec-11')['files'].pop()),
            ('other package path', lambda document: entry_for(document, 'nv-codec-11')['files'].append(
                deepcopy(other_package_file))),
            ('duplicate license path', lambda document: entry_for(document, 'nv-codec-11')['files'].append(
                deepcopy(entry_for(document, 'nv-codec-11')['files'][0]))),
            ('wrong catalog hash', lambda document: entry_for(document, 'nv-codec-11')['files'][0].update(
                sha256='0' * 64)),
            ('wrong source lock hash', lambda document: document.update(lock_sha256='0' * 64)),
        ]
        for label, mutate in cases:
            with self.subTest(case=label):
                fixture = deepcopy(catalog)
                mutate(fixture)
                with self.assertRaises(AssertionError):
                    self._assert_catalog_matches_lock(fixture, lock)

        file_record = entry_for(catalog, 'nv-codec-11')['files'][0]
        with tempfile.TemporaryDirectory() as directory:
            changed_file = Path(directory) / 'changed-license.h'
            shutil.copy2(REPO / 'licenses/media/upstream' / file_record['path'], changed_file)
            changed_file.write_bytes(changed_file.read_bytes() + b'fixture drift\n')
            with self.assertRaises(AssertionError):
                self._assert_catalog_matches_lock(
                    deepcopy(catalog), lock, file_overrides={file_record['path']: changed_file})


if __name__ == '__main__':
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('任务60回归仅在GitHub执行')
    unittest.main(verbosity=2)
