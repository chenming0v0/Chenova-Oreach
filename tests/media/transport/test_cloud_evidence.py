# SPDX-License-Identifier: AGPL-3.0-only
"""纯文件回归：精确 Rust 方法门禁及真实 Tailnet 生命周期接线。"""
import ast
from pathlib import Path
import re
import tempfile
import unittest
from stream_cloud_evidence import STREAM_TESTS, test_summary

HERE = Path(__file__).resolve().parent


class EvidenceTests(unittest.TestCase):
    def check(self, text, required=frozenset({'first', 'second'}), filtered=0):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'cargo.log'
            path.write_text(text, encoding='utf-8')
            return test_summary(path, set(required), filtered=filtered)

    def test_exact_methods_and_explicit_filter(self):
        text = ('test first ... ok\ntest second ... ok\n'
                'test result: ok. 2 passed; 0 failed; 0 ignored; 0 measured; 10 filtered out; finished in 1s\n')
        self.assertEqual(self.check(text, filtered=10)['tests'], ['first', 'second'])
        with self.assertRaises(ValueError):
            self.check(text)

    def test_missing_duplicate_skipped_failed_and_wrong_totals_are_rejected(self):
        good = ('test first ... ok\ntest second ... ok\n'
                'test result: ok. 2 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out; finished in 1s\n')
        cases = [good.replace('test second ... ok\n', ''),
                 good.replace('second ... ok', 'first ... ok'),
                 good.replace('second ... ok', 'second ... ignored'),
                 good.replace('second ... ok', 'second ... FAILED'),
                 good.replace('2 passed', '1 passed'),
                 good.replace('0 ignored', '1 ignored'),
                 good.replace('0 filtered', '1 filtered'),
                 good + 'test third ... ok\n', good + good,
                 good.replace('test result: ok.', 'test result: FAILED.')]
        for text in cases:
            with self.subTest(text=text), self.assertRaises(ValueError):
                self.check(text)

    def test_manifest_matches_actual_test_declarations(self):
        def methods(path):
            # 六通道任务在 Linux 运行，不收集仅为 Windows 编译的套接字用例。
            source = re.sub(r'#\[cfg\(windows\)\]\s*#\[test\]', '', path.read_text(encoding='utf-8'))
            return set(re.findall(r'#\[test\]\s*(?:#\[ignore[^\n]*\]\s*)?fn (\w+)\(', source))
        codec = {'stream_epoch_codec::' + name for name in methods(HERE / 'stream_epoch_codec.rs')}
        queue = {'limits::tailnet_video_queue::' + name for name in methods(HERE / 'tailnet_video_queue.rs')}
        self.assertEqual(STREAM_TESTS['unit'], codec | queue | {'tests::' + name for name in methods(HERE / 'unit.rs')})
        self.assertEqual(STREAM_TESTS['budget'] | STREAM_TESTS['quic'], methods(HERE / 'stream_epoch.rs') |
                         {'stream_packet_bounds::' + name for name in methods(HERE / 'stream_packet_bounds.rs')})
        self.assertEqual(STREAM_TESTS['tailnet'], {'stream_epoch_tailnet::' + name for name in methods(HERE / 'stream_epoch_tailnet.rs')})
        self.assertEqual([len(STREAM_TESTS[key]) for key in ('unit', 'budget', 'quic', 'tailnet')], [5, 3, 9, 3])

    def test_tailnet_target_runs_before_control_shutdown(self):
        source = (HERE / 'run_cloud.py').read_text(encoding='utf-8')
        ast.parse(source)
        control = source.index("env['OREACH_TSNET_TEST_CONTROL'] =")
        legacy = source.index("execute('tailnet',", control)
        restart = source.index("execute('stream-tailnet',", legacy)
        shutdown = source.index("(work / 'control-stop').touch()", restart)
        self.assertLess(control, legacy)
        self.assertLess(legacy, restart)
        self.assertLess(restart, shutdown)
        for label, group, filtered in [('stream-budget', 'budget', 12), ('stream-quic', 'quic', 6), ('stream-tailnet', 'tailnet', 12)]:
            self.assertIn(f"evidence / '{label}.log', proof.STREAM_TESTS['{group}'], filtered={filtered}", source)
        self.assertIn("'--include-ignored', '--show-output', '--test-threads=1'", source)


if __name__ == '__main__':
    unittest.main(verbosity=2)
