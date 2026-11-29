# SPDX-License-Identifier: AGPL-3.0-only
"""任务60云端回归；本机仅静态读取此文件，不运行测试。"""
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest import mock

REPO = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(REPO / 'scripts/media'))
from archive_io import sha256
from cloud_audio import analyze
from provenance import checksum_directory
from source_lock import load_lock
from windows_dependencies import first_value, read_desc
from prepare_interactive import verify


class IntegrationTests(unittest.TestCase):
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

    def test_bundle_verifier_rejects_modified_binary_and_wrong_run(self):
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

    def test_silent_audio_is_never_accepted(self):
        with self.assertRaises(ValueError):
            analyze([0.0] * 96000, 587, 48000)
        with self.assertRaises(ValueError):
            analyze([], 587, 48000)

    def test_source_catalog_matches_current_lock(self):
        catalog = json.loads((REPO / 'licenses/media/catalog.json').read_text(encoding='utf-8'))
        self.assertEqual(catalog['lock_sha256'], load_lock()['_sha256'])
        for package in catalog['packages']:
            for file in package['files']:
                self.assertEqual(sha256(REPO / 'licenses/media/upstream' / file['path']), file['sha256'])


if __name__ == '__main__':
    if os.environ.get('GITHUB_ACTIONS') != 'true':
        raise SystemExit('任务60回归仅在GitHub执行')
    unittest.main(verbosity=2)
