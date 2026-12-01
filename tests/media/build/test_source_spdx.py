# SPDX-License-Identifier: AGPL-3.0-only
"""多语言 SPDX 角色扫描器的纯 Python 文件夹具。"""
import json
from pathlib import Path
import sys
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from check_source_spdx import LicenseScanError, scan_source_tree
from vendor_source_fixture import VendorChecks


class SourceSpdxTests(VendorChecks, unittest.TestCase):
    scan_error = LicenseScanError

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.lock_path = self.root / 'upstreams.lock.json'
        self.tracked = set()
        self._make_fixture()

    def tearDown(self):
        self.temp.cleanup()

    def write(self, path, text, *, tracked=True):
        target = self.root / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding='utf-8', newline='\n')
        if tracked:
            self.tracked.add(path)
        return target

    @staticmethod
    def source_text(path, license_expression):
        suffix = Path(path).suffix.lower()
        if suffix == '.py':
            return f'# SPDX-License-Identifier: {license_expression}\nvalue = 1\n'
        if suffix in {'.h', '.hpp', '.hh', '.hxx'}:
            return f'/* SPDX-License-Identifier: {license_expression} */\nint value;\n'
        return f'// SPDX-License-Identifier: {license_expression}\nint value;\n'

    def _make_fixture(self):
        lock = {
            'packages': [
                {
                    'id': 'sunshine', 'license': 'GPL-3.0-only',
                    'patch_series': [
                        {'path': 'engine/host/windows/upstream/0001-controlled.patch'}
                    ],
                },
                {
                    'id': 'libvirtualhid', 'license': 'MIT',
                    'patch_series': [
                        {'path': 'scripts/media/patches/0001-input.patch'}
                    ],
                },
                {
                    'id': 'vendor-expression', 'license': 'Apache-2.0 OR MIT',
                    'patch_series': [],
                },
            ],
            'integration_files': [
                {
                    'path': 'third_party/media/patches/vendor/0001-integration.patch',
                    'component': 'vendor-expression',
                    'license': 'Apache-2.0 OR MIT',
                    'source_license': 'Apache-2.0 OR MIT',
                }
            ],
            'android_host': {
                'core_sources': 'engine/host/android/native/source-manifest.cmake'
            },
        }
        self.lock_path.write_text(json.dumps(lock, indent=2), encoding='utf-8', newline='\n')

        files = {
            'engine/core/src/lib.rs': 'AGPL-3.0-only',
            'engine/core/src/bridge.c': 'AGPL-3.0-only',
            'engine/core/include/bridge.h': 'AGPL-3.0-only',
            'engine/core/include/bridge.hpp': 'AGPL-3.0-only',
            'engine/ci/check.py': 'AGPL-3.0-only',
            'engine/native/tsnet/route.go': 'AGPL-3.0-only',
            'engine/client/android/native/adapter.kt': 'AGPL-3.0-only',
            'engine/client/android/native/audio_opus.cpp': 'GPL-3.0-only',
            'engine/client/android/java/io/github/chenming0v0/oreach/media/client/AudioOutput.java': 'GPL-3.0-only',
            'engine/client/android/java/io/github/chenming0v0/oreach/media/client/CodecDecoder.java': 'GPL-3.0-only',
            'engine/client/windows/native/display.cpp': 'GPL-3.0-only',
            'engine/client/windows/native/display.h': 'GPL-3.0-only',
            'engine/host/android/native/audio_android.cpp': 'GPL-3.0-only',
            'engine/build/generated.cpp': 'WRONG-BUILD-OUTPUT-LICENSE',
            'engine/cache/generated.go': 'WRONG-CACHE-LICENSE',
            'engine/output/generated.py': 'WRONG-OUTPUT-LICENSE',
        }
        for path, license_expression in files.items():
            self.write(path, self.source_text(path, license_expression))

        self.write(
            'engine/client/windows/sources.json',
            json.dumps({
                'upstream': {
                    'repository': 'https://example.invalid/moonlight-qt',
                    'license': 'GPL-3.0-only',
                    'source_sha256': {'app/example.cpp': '0' * 64},
                }
            }),
        )
        self.write(
            'engine/client/android/SOURCES.md',
            '# Android fixture\n\n'
            '本目录的 GPL 文件采用 GPL-3.0-only。\n\n'
            '| 本目录文件 | 来源 |\n|---|---|\n'
            '| `java/.../CodecDecoder.java` | Moonlight Android |\n'
            '| `native/audio_opus.cpp` | Moonlight Android |\n'
            '| `java/.../AudioOutput.java` | Moonlight Android |\n',
        )
        self.write(
            'engine/host/android/native/source-manifest.cmake',
            '# SPDX-License-Identifier: AGPL-3.0-only\n'
            'set(OREACH_ANDROID_HOST_SOURCES native/audio_android.cpp)\n',
        )
        patches = {
            'engine/host/windows/upstream/0001-controlled.patch': 'GPL-3.0-only',
            'scripts/media/patches/0001-input.patch': 'MIT',
            'third_party/media/patches/vendor/0001-integration.patch': 'Apache-2.0 OR MIT',
        }
        for path, license_expression in patches.items():
            self.write(
                path,
                f'# SPDX-License-Identifier: {license_expression}\n'
                '--- a/source.cpp\n+++ b/source.cpp\n@@ -1 +1 @@\n-old\n+new\n',
            )

    def scan(self):
        return scan_source_tree(self.root, self.lock_path, self.tracked)

    def test_valid_multilanguage_sources_and_locked_patch_expressions(self):
        result = self.scan()
        self.assertEqual(result['source_count'], 13)
        self.assertEqual(result['patch_count'], 3)

    def test_cpp_from_moonlight_cannot_be_mislabeled_agpl(self):
        self.write(
            'engine/client/windows/native/display.cpp',
            self.source_text('engine/client/windows/native/display.cpp', 'AGPL-3.0-only'),
        )
        with self.assertRaisesRegex(LicenseScanError, '来源角色要求 GPL-3.0-only'):
            self.scan()

    def test_oreach_agpl_glue_cannot_be_mislabeled_gpl(self):
        self.write('engine/core/src/lib.rs', self.source_text('engine/core/src/lib.rs', 'GPL-3.0-only'))
        with self.assertRaisesRegex(LicenseScanError, '来源角色要求 AGPL-3.0-only'):
            self.scan()

    def test_patch_without_spdx_fails(self):
        self.write(
            'third_party/media/patches/vendor/0001-integration.patch',
            '--- a/source.cpp\n+++ b/source.cpp\n@@ -1 +1 @@\n-old\n+new\n',
        )
        with self.assertRaisesRegex(LicenseScanError, '只能有一个有效 SPDX 标记'):
            self.scan()

    def test_go_source_with_wrong_role_license_fails(self):
        self.write('engine/native/tsnet/route.go', self.source_text('engine/native/tsnet/route.go', 'BSD-3-Clause'))
        with self.assertRaisesRegex(LicenseScanError, '来源角色要求 AGPL-3.0-only'):
            self.scan()

    def test_changed_lock_patch_target_path_fails(self):
        lock = json.loads(self.lock_path.read_text(encoding='utf-8'))
        lock['integration_files'][0]['path'] = 'third_party/media/patches/vendor/renamed.patch'
        self.lock_path.write_text(json.dumps(lock), encoding='utf-8', newline='\n')
        with self.assertRaisesRegex(LicenseScanError, '来源锁目标缺失或路径已变化'):
            self.scan()

    def test_vendor_patch_must_match_complete_locked_expression(self):
        self.write(
            'third_party/media/patches/vendor/0001-integration.patch',
            '# SPDX-License-Identifier: Apache-2.0\n'
            '--- a/source.cpp\n+++ b/source.cpp\n@@ -1 +1 @@\n-old\n+new\n',
        )
        with self.assertRaisesRegex(LicenseScanError, '来源锁要求 Apache-2.0 OR MIT'):
            self.scan()

    def test_build_cache_and_output_are_skipped(self):
        result = self.scan()
        self.assertEqual(result['source_count'], 13)
        self.assertIn('engine/build/generated.cpp', self.tracked)


if __name__ == '__main__':
    unittest.main(verbosity=2)
