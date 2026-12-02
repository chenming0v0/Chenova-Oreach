# SPDX-License-Identifier: AGPL-3.0-only
"""用独立小型文件验证完整来源拒收路径；实际生产摘要另由来源门禁核对。"""
import copy
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import check_sources
from source_patch import apply, digest


class SourceTests(unittest.TestCase):
    def test_source_lock_patch_result_missing_file_and_requirements_drift(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            files = {'src.c': b'CBR = 0;\n'}
            diff = b'--- a/src.c\n+++ b/src.c\n@@ -1 +1 @@\n-CBR = 0;\n+CBR = 1;\n'
            after = dict(files)
            changes = apply(after, diff)
            req = {'video_overhead': 64, 'max_audio_payload': 1320,
                   'max_control_payload': 900, 'requested_video_packet_size': 1024}
            pkg = {'id': 'fixture', 'revision': 'a' * 40, 'archive_url': 'https://example.invalid/fixed',
                   'archive_sha256': 'b' * 64, 'gitlinks': [], 'patch_series': []}
            reference = {'packages': [{**pkg, 'files': {'src.c': digest(files['src.c'])}}],
                         'repository_files': {'change.patch': digest(diff)}, 'windows_ffmpeg': {},
                         'patched_sources': [{'name': 'fixture', 'package': 'fixture', 'prefix': '',
                            'patches': ['change.patch'], 'changes': changes,
                            'files': {'src.c': digest(after['src.c'])}}],
                         'requirements': req, 'requirements_files': {'ffi.rs': 1}}
            lock = {'packages': [pkg], 'windows': {'ffmpeg': {}}}
            contents = {'upstream-evidence.json': json.dumps(reference).encode(),
                        'third_party/media/upstreams.lock.json': json.dumps(lock).encode(),
                        'fixture/src.c': files['src.c'], 'change.patch': diff,
                        'ffi.rs': ('DatagramRequirements { ' + ', '.join(f'{k}: {v}' for k, v in req.items()) + ' }').encode()}
            def restore():
                for name, raw in contents.items():
                    p = root / name
                    p.parent.mkdir(parents=True, exist_ok=True)
                    p.write_bytes(raw)
            with patch.object(check_sources, 'HERE', root):
                restore()
                self.assertTrue(check_sources.verify(root, root)['passed'])
                for name in ['fixture/src.c', 'change.patch', 'ffi.rs']:
                    restore()
                    p = root / name
                    p.write_bytes(p.read_bytes().replace(b'1320', b'1321') if name == 'ffi.rs' else p.read_bytes() + b'changed\n')
                    with self.subTest(path=name), self.assertRaises(ValueError):
                        check_sources.verify(root, root)
                restore()
                (root / 'fixture/src.c').unlink()
                with self.assertRaises(FileNotFoundError):
                    check_sources.verify(root, root)
                restore()
                changed = copy.deepcopy(lock)
                changed['packages'][0]['revision'] = 'c' * 40
                (root / 'third_party/media/upstreams.lock.json').write_text(json.dumps(changed))
                with self.assertRaises(ValueError):
                    check_sources.verify(root, root)
                restore()
                changed = copy.deepcopy(reference)
                changed['patched_sources'][0]['files']['src.c'] = digest(b'wrong result')
                (root / 'upstream-evidence.json').write_text(json.dumps(changed))
                with self.assertRaises(ValueError):
                    check_sources.verify(root, root)

    def test_patch_context_drift_is_rejected(self):
        with self.assertRaises(ValueError):
            apply({'src.c': b'changed;\n'}, b'--- a/src.c\n+++ b/src.c\n@@ -1 +1 @@\n-CBR;\n+VBR;\n')
