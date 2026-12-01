# SPDX-License-Identifier: AGPL-3.0-only
"""多语言 SPDX 与固定来源补丁许可映射的标准库回归。"""
import hashlib
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest

REPO = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(Path(__file__).parent))
from check_spdx_coverage import (
    ANDROID_GPL_FILES,
    CODE_SUFFIXES,
    GPL_PATCH_BINDINGS,
    LicenseCheckError,
    PATCH_LICENSE,
    SOURCE_ROOTS,
    scan_repository,
)

from vendor_source_fixture import VendorChecks

FIXTURE_PATCH = 'third_party/media/patches/vendor/0001-vendor.patch'
FIXTURE_GPL_PATCH = 'third_party/media/patches/sunshine-android/0001-android-platform-lifecycle.patch'
FIXTURE_PACKAGE_PATCH = 'scripts/media/patches/vendor-policy.patch'
FIXTURE_SUNSHINE_REVISION = 'a' * 40
FIXTURE_VENDOR_REVISION = 'b' * 40


def _comment(relative):
    suffix = Path(relative).suffix.lower()
    if suffix == '.py':
        return '#'
    if suffix == '.h':
        return '/*'
    return '//'


def _write_source(root, relative, license_expression, body='fixture body'):
    path = root / relative
    path.parent.mkdir(parents=True, exist_ok=True)
    marker = f'SPDX-License-Identifier: {license_expression}'
    if _comment(relative) == '/*':
        header = f'/* {marker} */'
    else:
        header = f'{_comment(relative)} {marker}'
    path.write_text(f'{header}\n{body}\n', encoding='utf-8', newline='\n')
    return path


def _write_lock(root):
    package_patch = _write_source(root, FIXTURE_PACKAGE_PATCH, 'MIT', 'lock-bound package patch')
    package_patch.write_text('package patch fixture\n', encoding='utf-8', newline='\n')
    integration_patch = _write_source(root, FIXTURE_PATCH, 'MIT', 'locked patch fixture')
    gpl_patch = _write_source(root, FIXTURE_GPL_PATCH, PATCH_LICENSE, 'fixed Sunshine GPL patch fixture')
    packages = [
        {
            'id': 'sunshine', 'license': 'GPL-3.0-only',
            'revision': FIXTURE_SUNSHINE_REVISION, 'source_subdir': 'sunshine',
            'patch_series': [],
        },
        {
            'id': 'vendor-test', 'license': 'MIT',
            'revision': FIXTURE_VENDOR_REVISION, 'source_subdir': 'vendor-test',
            'patch_series': [{
                'path': FIXTURE_PACKAGE_PATCH,
                'sha256': hashlib.sha256(package_patch.read_bytes()).hexdigest(),
            }],
        },
    ]
    binding = GPL_PATCH_BINDINGS[FIXTURE_GPL_PATCH]
    lock = {
        'schema': 1,
        'android_host': {'sunshine_base': binding['target']},
        'packages': packages,
        'integration_files': [{
            'path': FIXTURE_PATCH,
            'sha256': hashlib.sha256(integration_patch.read_bytes()).hexdigest(),
            'license': 'MIT', 'component': 'vendor-test',
            'target': 'sources/vendor-test',
            'source_revision': FIXTURE_VENDOR_REVISION,
            'source_license': 'MIT',
        }, {
            'path': FIXTURE_GPL_PATCH,
            'sha256': hashlib.sha256(gpl_patch.read_bytes()).hexdigest(),
            'license': PATCH_LICENSE,
            'component': binding['component'],
            'target': binding['target'],
            'source_revision': FIXTURE_SUNSHINE_REVISION,
            'source_license': 'GPL-3.0-only',
        }],
    }
    path = root / 'third_party/media/upstreams.lock.json'
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(lock, indent=2) + '\n', encoding='utf-8', newline='\n')
    return lock


def _write_fixture(root):
    for directory in SOURCE_ROOTS:
        (root / directory).mkdir(parents=True, exist_ok=True)
    for relative in [
        'engine/core/src/glue.rs',
        'engine/native/tsnet/main.go',
        'engine/media-api/tests/abi_smoke.c',
        'engine/media-api/tests/abi_smoke.cpp',
        'engine/client/windows/native/renderer.cpp',
        'engine/client/windows/native/audio.h',
        'engine/host/android/native/audio_android.cpp',
        'scripts/media/fixture.py',
        'tests/media/build/fixture.py',
        'tests/media/protocol/fixture.rs',
        'tests/media/windows-client/fixture.cpp',
        'tests/media/windows-host/fixture.h',
        'tests/media/android-client/fixture.java',
        'tests/media/android-host/fixture.kt',
        'app/src/Main.kt',
        'androidApp/src/Main.java',
        'desktopApp/src/Main.kt',
        'contracts/abi.rs',
    ]:
        license_expression = 'GPL-3.0-only' if (
            relative.startswith('engine/client/windows/native/')
            or relative == 'engine/host/android/native/audio_android.cpp'
        ) else 'AGPL-3.0-only'
        _write_source(root, relative, license_expression)

    for relative in (
            'settings.gradle.kts', 'build.gradle.kts', 'desktopApp/build.gradle.kts',
            'androidApp/build.gradle.kts', 'app/build.gradle.kts'):
        _write_source(root, relative, 'AGPL-3.0-only')

    for relative in ANDROID_GPL_FILES:
        _write_source(root, relative, 'GPL-3.0-only')

    windows_sources = root / 'engine/client/windows/sources.json'
    windows_sources.write_text(json.dumps({
        'upstream': {
            'repository': 'https://github.com/moonlight-stream/moonlight-qt',
            'revision': 'c' * 40,
            'license': 'GPL-3.0-only',
            'source_sha256': {'app/example.cpp': 'd' * 64},
        },
    }, indent=2) + '\n', encoding='utf-8', newline='\n')
    (root / 'engine/client/windows/SOURCES.md').write_text(
        'Moonlight Qt reference uses GPL-3.0-only for native sources.\n',
        encoding='utf-8', newline='\n')
    android_names = ', '.join(Path(path).name for path in sorted(ANDROID_GPL_FILES))
    (root / 'engine/client/android/SOURCES.md').write_text(
        f'Moonlight Android GPL-3.0-only source files: {android_names}.\n',
        encoding='utf-8', newline='\n')
    return _write_lock(root)


def _workflow_job(text, name):
    lines = text.splitlines()
    start = next((index for index, line in enumerate(lines)
                  if line == f'  {name}:'), None)
    if start is None:
        return ''
    end = next((index for index in range(start + 1, len(lines))
                if lines[index].startswith('  ') and not lines[index].startswith('    ')
                and lines[index].endswith(':')), len(lines))
    return '\n'.join(lines[start:end])


class SpdxCoverageTests(VendorChecks, unittest.TestCase):
    scan_error = LicenseCheckError

    def scan(self):
        return scan_repository(self.root)

    def write(self, relative, text):
        path = self.root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding='utf-8', newline='\n')

    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix='oreach-spdx-fixture-')
        self.root = Path(self.temporary.name)
        self.lock = _write_fixture(self.root)

    def tearDown(self):
        self.temporary.cleanup()

    def test_multilanguage_and_locked_third_party_licenses_pass(self):
        report = scan_repository(self.root)
        self.assertGreaterEqual(report['code_files'], 18)
        self.assertEqual(report['locked_integration_patches'], 2)
        self.assertEqual(report['locked_package_patches'], 1)
        self.assertTrue({'.rs', '.c', '.cpp', '.h', '.java', '.kt', '.go', '.py'} <= CODE_SUFFIXES)

    def test_real_source_archive_tree_passes(self):
        report = scan_repository(REPO)
        self.assertGreater(report['code_files'], 200)
        self.assertEqual(report['locked_integration_patches'], 4)

    def test_source_build_directory_is_included_in_file_count(self):
        before = scan_repository(self.root)['code_files']
        _write_source(self.root, 'tests/media/build/new_fixture.py', 'AGPL-3.0-only')
        report = scan_repository(self.root)
        self.assertEqual(report['code_files'], before + 1)

    def test_wrong_license_in_source_build_directory_fails(self):
        _write_source(self.root, 'tests/media/build/new_fixture.py', 'GPL-3.0-only')
        with self.assertRaisesRegex(LicenseCheckError, 'new_fixture.py: SPDX 与来源许可不匹配'):
            scan_repository(self.root)

    def test_unmarked_source_build_directory_file_fails(self):
        path = self.root / 'tests/media/build/new_fixture.py'
        path.write_text('fixture body', encoding='utf-8')
        with self.assertRaisesRegex(LicenseCheckError, 'new_fixture.py: 缺少唯一的 SPDX 标记'):
            scan_repository(self.root)

    def test_generated_build_output_is_skipped(self):
        before = scan_repository(self.root)['code_files']
        generated = self.root / 'tests/media/build/build/generated.py'
        generated.parent.mkdir(parents=True, exist_ok=True)
        generated.write_text('generated output without SPDX', encoding='utf-8')
        report = scan_repository(self.root)
        self.assertEqual(report['code_files'], before)

    def test_cpp_gpl_derivative_mislabeled_agpl_fails(self):
        _write_source(self.root, 'engine/client/windows/native/renderer.cpp', 'AGPL-3.0-only')
        with self.assertRaisesRegex(LicenseCheckError, 'renderer.cpp: SPDX 与来源许可不匹配'):
            scan_repository(self.root)

    def test_reorder_gpl_role_is_checked_without_changing_python_role(self):
        relative = 'tests/media/windows-client/reorder/bridge_regression.cpp'
        _write_source(self.root, relative, 'GPL-3.0-only')
        _write_source(self.root, 'tests/media/windows-client/reorder/verify.py', 'AGPL-3.0-only')
        scan_repository(self.root)
        _write_source(self.root, relative, 'AGPL-3.0-only')
        with self.assertRaisesRegex(LicenseCheckError, 'bridge_regression.cpp: SPDX 与来源许可不匹配'):
            scan_repository(self.root)

    def test_agpl_glue_mislabeled_gpl_fails(self):
        _write_source(self.root, 'engine/core/src/glue.rs', 'GPL-3.0-only')
        with self.assertRaisesRegex(LicenseCheckError, 'glue.rs: SPDX 与来源许可不匹配'):
            scan_repository(self.root)

    def test_unmarked_locked_patch_fails_without_echoing_body(self):
        patch = self.root / FIXTURE_PATCH
        patch.write_text('secret-fixture-patch-body\n', encoding='utf-8', newline='\n')
        with self.assertRaises(LicenseCheckError) as caught:
            scan_repository(self.root)
        self.assertIn('0001-vendor.patch: 缺少唯一的 SPDX 标记', str(caught.exception))
        self.assertNotIn('secret-fixture-patch-body', str(caught.exception))

    def test_go_source_with_wrong_role_license_fails(self):
        _write_source(self.root, 'engine/native/tsnet/main.go', 'GPL-3.0-only')
        with self.assertRaisesRegex(LicenseCheckError, 'main.go: SPDX 与来源许可不匹配'):
            scan_repository(self.root)

    def test_changed_lock_patch_path_fails_closed(self):
        self.lock['integration_files'][0]['path'] = 'third_party/media/patches/vendor/renamed.patch'
        lock_path = self.root / 'third_party/media/upstreams.lock.json'
        lock_path.write_text(json.dumps(self.lock, indent=2) + '\n', encoding='utf-8', newline='\n')
        with self.assertRaises(LicenseCheckError) as caught:
            scan_repository(self.root)
        self.assertIn('0001-vendor.patch: 补丁目标未绑定来源锁', str(caught.exception))
        self.assertIn('renamed.patch: 来源锁补丁目标不存在', str(caught.exception))

    def test_changed_lock_target_tree_fails_closed(self):
        self.lock['integration_files'][0]['target'] = 'sources/another-component'
        lock_path = self.root / 'third_party/media/upstreams.lock.json'
        lock_path.write_text(json.dumps(self.lock, indent=2) + '\n', encoding='utf-8', newline='\n')
        with self.assertRaisesRegex(LicenseCheckError, '锁定补丁目标与组件来源树不一致'):
            scan_repository(self.root)

    def test_fixed_gpl_patch_rejects_matching_but_wrong_agpl_lock_and_header(self):
        patch = self.root / FIXTURE_GPL_PATCH
        patch.write_text('# SPDX-License-Identifier: AGPL-3.0-only\nwrong role\n',
                         encoding='utf-8', newline='\n')
        record = next(item for item in self.lock['integration_files']
                      if item['path'] == FIXTURE_GPL_PATCH)
        record['license'] = 'AGPL-3.0-only'
        record['sha256'] = hashlib.sha256(patch.read_bytes()).hexdigest()
        lock_path = self.root / 'third_party/media/upstreams.lock.json'
        lock_path.write_text(json.dumps(self.lock, indent=2) + '\n',
                             encoding='utf-8', newline='\n')
        with self.assertRaisesRegex(LicenseCheckError, 'GPL 来源补丁角色与固定绑定不一致'):
            scan_repository(self.root)

    def test_wrong_third_party_expression_fails(self):
        self.lock['integration_files'][0]['license'] = 'Apache-2.0'
        lock_path = self.root / 'third_party/media/upstreams.lock.json'
        lock_path.write_text(json.dumps(self.lock, indent=2) + '\n', encoding='utf-8', newline='\n')
        with self.assertRaisesRegex(LicenseCheckError, '0001-vendor.patch: SPDX 与来源许可不匹配'):
            scan_repository(self.root)

    def test_package_entrypoint_keeps_vendor_resources_and_sbom(self):
        import zipfile
        from unittest import mock
        import package_sources
        from vendor_source_fixture import CATALOG, VENDOR_SOURCE, write_vendor_fixture

        with tempfile.TemporaryDirectory(prefix='oreach-package-fixture-') as temporary:
            base = Path(temporary)
            root, sources, output = base / 'repo', base / 'sources', base / 'output'
            root.mkdir()
            write_vendor_fixture(root)
            for relative, text in {
                    'engine/client/android/compat/com/limelight/BuildConfig.java': '// SPDX-License-Identifier: AGPL-3.0-only\n',
                    'androidApp/src/main/res/values/moonlight_decoder.xml': '<resources/>\n',
                    'engine/client/android/SOURCES.md': 'org.jcodec:jcodec:0.2.5\n',
                    'third_party/media/README.md': 'fixture', 'NOTICE.media.md': 'fixture',
                    '.github/workflows/media-source-control2.yml': 'fixture', 'LICENSE': 'fixture',
            }.items():
                path = root / relative
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(text, encoding='utf-8', newline='\n')
            (root / 'licenses/media').mkdir(parents=True)
            (root / 'tests/media/build').mkdir(parents=True)
            (sources / 'sources').mkdir(parents=True)
            (sources / 'source-ledger.json').write_text('{}', encoding='utf-8')
            lock_path = base / 'upstreams.lock.json'
            lock_path.write_text('{}', encoding='utf-8')
            info = {'source_sha': 'a' * 40, 'created_utc': '2026-12-01T00:00:00Z'}
            with (mock.patch.object(package_sources, 'REPO', root),
                  mock.patch.object(package_sources, 'load_lock', return_value={'packages': []}),
                  mock.patch.object(package_sources, 'fetch'),
                  mock.patch.object(package_sources, 'verify_tree'),
                  mock.patch.object(package_sources, 'collect_licenses'),
                  mock.patch.object(package_sources, 'verify_patch_license_archive'),
                  mock.patch.object(package_sources, 'build_info', return_value=info)):
                package_sources.package(lock_path, sources, output)
            with zipfile.ZipFile(output / 'media-sources.zip') as archive:
                for relative in (VENDOR_SOURCE, CATALOG,
                                 'engine/client/android/compat/com/limelight/BuildConfig.java',
                                 'androidApp/src/main/res/values/moonlight_decoder.xml',
                                 'engine/client/android/SOURCES.md'):
                    self.assertEqual(archive.read('oreach/' + relative), (root / relative).read_bytes())
                ledger = json.loads(archive.read('vendor-sources.json'))
                sbom = json.loads(archive.read('media-sbom.spdx.json'))
                self.assertEqual(sbom['packages'][0]['versionInfo'], ledger['components'][0]['revision'])
                self.assertEqual(sbom['packages'][0]['licenseDeclared'], 'GPL-3.0-only')
                self.assertIn('SPDXRef-vendor-moonlight-android',
                              [relationship['relatedSpdxElement'] for relationship in sbom['relationships']])

    def test_hosted_license_and_final_gate_wiring_remain_connected(self):
        source_workflow = (REPO / '.github/workflows/media-source-control2.yml').read_text(encoding='utf-8')
        media_workflow = (REPO / '.github/workflows/media-control2.yml').read_text(encoding='utf-8')
        source_job = _workflow_job(source_workflow, 'source-license')
        gate_job = _workflow_job(media_workflow, 'windows-media-gate')
        producer_job = _workflow_job(media_workflow, 'sources-and-sunshine')
        self.assertEqual(source_workflow.count('python -B tests/media/build/test_spdx_coverage.py'), 1)
        self.assertIn('needs: branch-policy', producer_job)
        self.assertIn('uses: ./.github/workflows/media-source-control2.yml', producer_job)
        self.assertIn('needs:', gate_job)
        self.assertIn('sources-and-sunshine', gate_job)
        self.assertIn('Static archive and patch regressions', source_job)
        self.assertIn('python -B tests/media/build/test_spdx_coverage.py', source_job)


if __name__ == '__main__':
    if os.environ.get('GITHUB_ACTIONS') == 'true':
        unittest.main(verbosity=2)
    elif len(sys.argv) > 1 and sys.argv[1] == '--local':
        unittest.main(verbosity=2)
    else:
        raise SystemExit('fixture 回归仅由 hosted workflow 或 --local 显式调用')
