# SPDX-License-Identifier: AGPL-3.0-only
"""只用报告和临时文件验证出包门禁，不加载 DLL 或运行媒体。"""
import importlib.util
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / 'scripts/release_media'))
spec = importlib.util.spec_from_file_location('windows_verify', REPO / 'scripts/windows-verify.py')
verify = importlib.util.module_from_spec(spec)
spec.loader.exec_module(verify)


class WindowsFinalizeTests(unittest.TestCase):
    def setUp(self):
        parent = Path(os.environ['RELEASE_FIXTURE_ROOT'])
        parent.mkdir(parents=True, exist_ok=True)
        self.temp = tempfile.TemporaryDirectory(dir=parent)
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        (self.root / 'checks').mkdir()
        for name in (f'{verify.PREFIX}-portable.zip', f'Chenova-Oreach-v{verify.VERSION}-source.zip',
                     f'Chenova-Oreach-v{verify.VERSION}-native-sources.zip'):
            (self.root / name).write_bytes(b'fixture')
        (self.root / 'Cargo.lock').write_text(
            '[[package]]\nname = "ornova"\nsource = "git+https://example.invalid/ornova#fixture"\n',
            encoding='utf-8')
        self.good = dict(ok=True, version=verify.VERSION, mediaPlatformConfigured=True,
                         dpapiRoundTrip=True, identityPersistence=True,
                         connection={'status': 'connected'}, probe={'message': 'fixture'})
        for name in ('image-self-test', 'portable-self-test', 'restored-media-dependency'):
            self.report(name, self.good)
        for name in ('image-media-load', 'portable-media-load'):
            self.report(name, dict(status='passed', libraries={str(n): {} for n in range(4)}))
        self.report('missing-dll', dict(ok=False, error='缺少引擎文件'))
        self.report('missing-media-dependency', dict(ok=False, error='Windows 媒体 DLL 加载失败：126'))
        self.report('ui-smoke', dict(status='skipped', reason='headless'))
        self.report('pe-dependencies', dict(dependencies=['fixture.dll'], unresolved=[]))
        env = dict(GITHUB_SHA='a' * 40, GITHUB_REF='refs/heads/dev',
                   GITHUB_REPOSITORY='chenming0v0/Chenova-Oreach', GITHUB_RUN_ID='1',
                   GITHUB_RUN_ATTEMPT='1', OREACH_RELEASE_PREVIEW='1')
        environment = patch.dict(os.environ, env)
        environment.start()
        self.addCleanup(environment.stop)
        candidate = patch.object(verify, 'record_candidate')
        candidate.start()
        self.addCleanup(candidate.stop)

    def report(self, name, value):
        (self.root / 'checks' / (name + '.json')).write_text(json.dumps(value), encoding='utf-8')

    def finalize(self):
        verify.finalize(self.root, installed=False, compliance=False)

    def test_complete_loading_and_recovery_reports_pass(self):
        self.finalize()
        self.assertTrue((self.root / 'SHA256SUMS').is_file())

    def test_old_self_tests_cannot_hide_media_failure(self):
        for name in ('image-self-test', 'portable-self-test', 'restored-media-dependency'):
            old = dict(self.good)
            del old['mediaPlatformConfigured']
            self.report(name, old)
            with self.subTest(report=name), self.assertRaisesRegex(ValueError, '应用媒体初始化未通过'):
                self.finalize()
            self.report(name, self.good)

    def test_missing_dependency_must_fail_for_media_loading(self):
        for bad in (dict(ok=True, error='Windows 媒体 DLL 加载失败'), dict(ok=False, error='其他错误')):
            self.report('missing-media-dependency', bad)
            with self.subTest(report=bad), self.assertRaisesRegex(ValueError, '应用媒体依赖缺失'):
                self.finalize()

    def test_existing_storage_and_loopback_checks_remain_required(self):
        for field, value in (('dpapiRoundTrip', False), ('identityPersistence', False),
                             ('connection', {'status': 'idle'}), ('probe', {'message': ''})):
            self.report('image-self-test', dict(self.good, **{field: value}))
            with self.subTest(field=field), self.assertRaises(ValueError):
                self.finalize()


if __name__ == '__main__':
    unittest.main(verbosity=2)
