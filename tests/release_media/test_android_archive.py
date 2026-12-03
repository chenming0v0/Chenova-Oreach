# SPDX-License-Identifier: AGPL-3.0-only
"""最终APK校验的文件夹具；ELF结构复用夹具，不装载或执行程序。"""
import importlib.util
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / 'scripts'))
sys.path.insert(0, str(REPO / 'scripts/release_media'))
spec = importlib.util.spec_from_file_location('android_release_media', REPO / 'scripts/android-release-media.py')
android = importlib.util.module_from_spec(spec)
spec.loader.exec_module(android)
from common import dump
from native_contract import ANDROID_LIBS, require_exports
from test_packaging import elf_fixture


class AndroidArchiveTests(unittest.TestCase):
    def test_every_production_dso_is_required(self):
        parent = Path(os.environ['RELEASE_FIXTURE_ROOT']); parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=parent) as temp:
            root = Path(temp)
            for missing in ANDROID_LIBS:
                path = root / 'app.apk'
                with zipfile.ZipFile(path, 'w') as archive:
                    for name in ANDROID_LIBS - {missing}:
                        archive.writestr('lib/arm64-v8a/' + name, b'fixture')
                # 基础APK/ELF审计单独测试；此夹具隔离发布必需集合，不将fixture当有效ELF。
                with patch.object(android, 'verify_apk', return_value={}):
                    with self.assertRaisesRegex(ValueError, '正式APK缺少'):
                        android.verify(path, root/'manifest.xml', 'arm64-v8a', False, root/'report.json')
                self.assertFalse((root/'report.json').exists())

    def test_final_apk_rejects_wrong_soname_and_missing_exports(self):
        abi = 'arm64-v8a'
        parent = Path(os.environ['RELEASE_FIXTURE_ROOT'])
        parent.mkdir(parents=True, exist_ok=True)
        record = dict(abi=abi, libraries={lib: {} for lib in ANDROID_LIBS
                                         if lib not in ('liboreach_app_registry.so', 'libjnidispatch.so')}, files={})
        with tempfile.TemporaryDirectory(dir=parent) as temp:
            root = Path(temp)
            for broken, reason in [('libc++_shared.so', '最终APK SONAME不符'),
                                   ('liboreach_tsnet.so', '缺少真实C ABI')]:
                with self.subTest(lib=broken), zipfile.ZipFile(root / 'app.apk', 'w') as archive:
                    archive.writestr('assets/release-media.json', json.dumps(record))
                    for lib in ANDROID_LIBS:
                        archive.writestr(f'lib/{abi}/{lib}', elf_fixture('wrong.so' if lib == broken else lib))
                # 其他库只隔离其导出清单，所有库仍读取真实 ELF 字符串表。
                def check_exports(lib, exports):
                    if lib == broken:
                        require_exports(lib, exports)
                with self.subTest(lib=broken), patch.object(android, 'verify_apk', return_value={}), \
                        patch.object(android, 'identity', return_value={}), \
                        patch.object(android, 'require_exports', side_effect=check_exports), \
                        self.assertRaisesRegex(ValueError, reason):
                    android.verify(root / 'app.apk', root / 'manifest.xml', abi, False, root / 'report.json')
                self.assertFalse((root / 'report.json').exists())

    def test_final_apk_declares_sources_delivered_separately(self):
        # 对应源码不进入APK：账本声明随发行集源码归档交付，APK内出现源码实体必须失败。
        import hashlib
        abi = 'arm64-v8a'
        parent = Path(os.environ['RELEASE_FIXTURE_ROOT'])
        parent.mkdir(parents=True, exist_ok=True)
        zips = {f'{prefix}/{ending}': b'zip' for prefix, ending in (
            (f'android-{abi}', 'media-sources.zip'), ('tsnet', 'go-sources.zip'), ('rust', 'rust-sources.zip'))}
        sources = {name: hashlib.sha256(content).hexdigest() for name, content in zips.items()}
        record = dict(abi=abi, libraries={lib: {} for lib in ANDROID_LIBS - android.SONAME_EXEMPT},
                      files={}, sources=sources)
        with tempfile.TemporaryDirectory(dir=parent) as temp:
            root = Path(temp)
            with zipfile.ZipFile(root / 'app.apk', 'w') as archive:
                archive.writestr('assets/release-media.json', json.dumps(record))
                for lib in ANDROID_LIBS:
                    soname = 'libjnidispatch.so.7' if lib == 'libjnidispatch.so' else lib
                    archive.writestr(f'lib/{abi}/{lib}', elf_fixture(soname))
            with patch.object(android, 'verify_apk', return_value={}), \
                    patch.object(android, 'identity', return_value={}), \
                    patch.object(android, 'require_exports'):
                android.verify(root / 'app.apk', root / 'manifest.xml', abi, False, root / 'report.json')
            report = json.loads((root / 'report.json').read_text(encoding='utf-8'))
            self.assertEqual(report['producer']['sources'], sources)

            with zipfile.ZipFile(root / 'embedded.apk', 'w') as archive:
                archive.writestr('assets/release-media.json', json.dumps(record))
                archive.writestr('assets/media-compliance/rust/rust-sources.zip', b'zip')
                for lib in ANDROID_LIBS:
                    archive.writestr(f'lib/{abi}/{lib}', elf_fixture(lib))
            with patch.object(android, 'verify_apk', return_value={}), \
                    patch.object(android, 'identity', return_value={}), \
                    patch.object(android, 'require_exports'), \
                    self.assertRaisesRegex(ValueError, '不得内嵌对应源码'):
                android.verify(root / 'embedded.apk', root / 'manifest.xml', abi, False, root / 'embedded.json')

    def test_final_apk_requires_source_declaration(self):
        abi = 'arm64-v8a'
        parent = Path(os.environ['RELEASE_FIXTURE_ROOT'])
        parent.mkdir(parents=True, exist_ok=True)
        record = dict(abi=abi, libraries={lib: {} for lib in ANDROID_LIBS - android.SONAME_EXEMPT}, files={})
        with tempfile.TemporaryDirectory(dir=parent) as temp:
            root = Path(temp)
            with zipfile.ZipFile(root / 'app.apk', 'w') as archive:
                archive.writestr('assets/release-media.json', json.dumps(record))
                for lib in ANDROID_LIBS:
                    archive.writestr(f'lib/{abi}/{lib}', elf_fixture(lib))
            with patch.object(android, 'verify_apk', return_value={}), \
                    patch.object(android, 'identity', return_value={}), \
                    patch.object(android, 'require_exports'), \
                    self.assertRaisesRegex(ValueError, '未声明随附对应源码'):
                android.verify(root / 'app.apk', root / 'manifest.xml', abi, False, root / 'report.json')

    def test_generated_binding_cannot_omit_route_api(self):
        from common import bindings
        parent=Path(os.environ['RELEASE_FIXTURE_ROOT']);parent.mkdir(parents=True,exist_ok=True)
        with tempfile.TemporaryDirectory(dir=parent) as temp:
            root=Path(temp)
            methods=['request','platformToken','shutdownMedia','configurePlatformTailscale',
                     'configurePlatformAndroid','androidMediaTakeRoute','androidMediaStatus',
                     'androidMediaStart','androidMediaInterrupt','androidMediaRelease','androidMediaIsAuthorized']
            prefix='package io.github.chenming0v0.oreach.ffi\n'
            (root/'ffi.kt').write_text(prefix+'\n'.join('fun '+name+'() {}' for name in methods))
            bindings(root,'android')
            (root/'ffi.kt').write_text(prefix+'\n'.join('fun '+name+'() {}' for name in methods[:-1]))
            with self.assertRaisesRegex(ValueError,'androidMediaIsAuthorized'): bindings(root,'android')


if __name__ == '__main__':
    unittest.main(verbosity=2)
