# SPDX-License-Identifier: AGPL-3.0-only
"""纯文件及内存反例，不启动测试服务、媒体或编译器。"""
import ast
import hashlib
from pathlib import Path
import unittest
from unittest.mock import patch

import tailnet_stream_evidence as evidence

ROOT = Path(__file__).resolve().parents[3]


def output(names, filtered=0):
    return '\n'.join([
        f'running {len(names)} tests',
        *(f'test {name} ... ok' for name in sorted(names)),
        f'test result: ok. {len(names)} passed; 0 failed; 0 ignored; '
        f'0 measured; {filtered} filtered out; finished in 1.23s',
    ]) + '\n'


class EvidenceTests(unittest.TestCase):
    def test_exact_stream_and_ordinary_results(self):
        for names, filtered in [({evidence.TAILNET_METHOD}, 3), (evidence.WIRE_METHODS, 1)]:
            result = evidence.verify_log('wire', output(names, filtered), names, filtered)
            self.assertEqual(result['passed'], len(names))
            self.assertEqual(result['filtered'], filtered)

    def test_rejects_incomplete_or_misleading_logs(self):
        name = evidence.TAILNET_METHOD
        good = output({name}, 3)
        damaged = [
            good.replace(f'test {name} ... ok\n', ''),
            good + f'test {name} ... ok\n',
            good.replace(f'test {name}', f'test wrong::{name}'),
            good.replace('... ok', '... ignored'),
            good.replace('... ok', '... FAILED'),
            good.replace('1 passed', '11 passed'),
            good.replace('0 failed', '1 failed'),
            good.replace('0 ignored', '1 ignored'),
            good.replace('3 filtered', '0 filtered'),
            good.replace('3 filtered', '13 filtered'),
            good.replace('0 measured', '1 measured'),
            good + good.splitlines()[-1] + '\n',
            good.replace('running 1 tests', 'running 0 tests'),
            good + 'test result: FAILED. 0 passed; 1 failed; 0 ignored;\n',
            good + 'error: test failed\n',
            good + "thread 'stage' panicked at fixture.rs:1\n",
        ]
        for index, text in enumerate(damaged):
            with self.subTest(index=index), self.assertRaises(ValueError):
                evidence.verify_log('wire', text, {name}, 3)

    def test_requires_each_stage_to_revoke_and_join_in_order(self):
        lines = [f'tailnet_stream_stage={stage} {event}' for stage in evidence.STAGES
                 for event in ['started', 'revoked_and_joined']]
        self.assertEqual(evidence.verify_stages('\n'.join(lines)), evidence.STAGES)
        for changed in [lines[:-1], lines[2:], lines + lines[:2], lines[2:] + lines[:2],
                        [line.replace('revoked_and_joined', 'closed') for line in lines]]:
            with self.assertRaises(ValueError):
                evidence.verify_stages('\n'.join(changed))

    def test_preserves_existing_counts_and_nine_stages(self):
        launcher = ast.parse((ROOT / 'tests/media/transport/tailnet_media_cloud.py').read_text())
        required = next(ast.literal_eval(n.value) for n in launcher.body
                        if isinstance(n, ast.Assign) and any(
                            isinstance(t, ast.Name) and t.id == 'REQUIRED' for t in n.targets))
        self.assertEqual({key: len(value) for key, value in required.items()}, {
            'tailnet_media_consent': 4, 'tailnet_media_control': 1,
            'tailnet_media_faults': 5, 'tailnet_media_transport': 2,
        })
        for names in required.values():
            evidence.verify_log('original', output(names), names)
            with self.assertRaises(ValueError):
                evidence.verify_log('original', output(names, 1), names)
        source = (ROOT / 'tests/media/manager/stream_wire.rs').read_text(encoding='utf-8')
        evidence.verify_wire_source(source)
        for changed in [source.replace('[1, 9, 2, 3, 4, 5, 6, 7, 8]', '[1, 2, 3]'),
                        source.replace('fn ' + next(iter(evidence.WIRE_METHODS)), 'fn changed_name')]:
            with self.assertRaises(ValueError):
                evidence.verify_wire_source(changed)

    def test_source_bytes_must_match_git_blob_and_include_dependencies(self):
        payload = b'source\n'
        blob = hashlib.sha1(b'blob 7\0' + payload).hexdigest()
        listing = '\n'.join(f'100644 {blob} 0\t{path}' for path in evidence.SOURCE_PATHS)
        with patch.object(Path, 'read_bytes', return_value=payload):
            hashes, blobs = evidence.source_manifest(ROOT, listing)
            self.assertEqual(len(hashes), len(evidence.SOURCE_PATHS))
            self.assertEqual(set(blobs.values()), {blob})
            for changed in [listing.replace(blob, '0' * 40, 1),
                            '\n'.join(listing.splitlines()[1:]),
                            listing.replace(' 0\t', ' 1\t', 1)]:
                with self.assertRaises(ValueError):
                    evidence.source_manifest(ROOT, changed)

    def test_exact_invocation_stays_inside_live_testcontrol(self):
        source = (ROOT / 'tests/media/transport/tailnet_media_cloud.py').read_text(encoding='utf-8')
        ready = source.index("env['OREACH_TSNET_TEST_CONTROL'] =")
        old = source.index('for target, required in REQUIRED.items():')
        exact = source.index("stream_output = execute('stream-tailnet'")
        stop = source.index('stop.touch()')
        self.assertLess(ready, old)
        self.assertLess(old, exact)
        self.assertLess(exact, stop)
        self.assertIn("'--test', 'media_stream_wire', TAILNET_METHOD, '--', '--include-ignored',\n            '--exact'", source)
        self.assertIn("verify_log('stream-tailnet', stream_output, {TAILNET_METHOD}, 3)", source)
        self.assertIn("'media_presented': False", source)


if __name__ == '__main__':
    unittest.main()
