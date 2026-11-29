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
from native_contract import ANDROID_LIBS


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
