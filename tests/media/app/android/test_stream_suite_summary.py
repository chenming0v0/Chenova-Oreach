# SPDX-License-Identifier: AGPL-3.0-only
import copy
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
import stream_suite_summary as summary


class StreamSuiteSummaryTests(unittest.TestCase):
    def setUp(self):
        self.environment = dict(GITHUB_REPOSITORY='example/repo', GITHUB_SHA='a' * 40,
                                GITHUB_RUN_ID='123', GITHUB_RUN_ATTEMPT='2')
        self.binding = dict(repository='example/repo', source_sha='a' * 40, run_id='123', run_attempt='2')
        self.suite = dict(status='passed', errors=[], binding=self.binding, scenarios=[
            dict(case=case, audio=audio, options=summary.OPTIONS.copy(), exit_code=0, validation={'status': 'passed'})
            for case, audio in summary.EXPECTED])

    def fixture(self, root, suite):
        (root / 'suite-status.json').write_text(json.dumps(suite), encoding='utf-8')
        for row in suite['scenarios']:
            directory = root / row['case'] / f"audio-{str(row['audio']).lower()}"
            if row['case'] == 'streamChangeProjectionStop': directory /= 'stage-input_paused-fps-30'
            if row['case'] == 'streamChangePhaseStop': directory /= 'phase-awaiting_receipts'
            directory.mkdir(parents=True, exist_ok=True)
            (directory / 'runner.log').write_text('explicit fixture', encoding='utf-8')
            (directory / 'run-status.json').write_text(json.dumps(dict(status='passed', case=row['case'],
                                                                    audio_requested=row['audio'])), encoding='utf-8')
            (directory / 'SHA256SUMS').write_text(''.join(
                f'{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.name}\n'
                for p in sorted(directory.iterdir()) if p.name != 'SHA256SUMS'), encoding='utf-8')
        return root

    def test_complete_seven_rounds_and_binding_required(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = self.fixture(Path(tmp), self.suite)
            self.assertEqual(summary.verify(root, self.environment), self.suite)
            for mutation in [lambda d: d['scenarios'].pop(), lambda d: d['binding'].update(run_attempt='1'),
                             lambda d: d['errors'].append('failed'), lambda d: d.update(status='running')]:
                invalid = copy.deepcopy(self.suite); mutation(invalid)
                (root / 'suite-status.json').write_text(json.dumps(invalid), encoding='utf-8')
                with self.assertRaises(ValueError): summary.verify(root, self.environment)

    def test_wrong_case_options_exit_and_validation_are_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = self.fixture(Path(tmp), self.suite)
            for change in [dict(case='unexpected'), dict(audio=True), dict(options={}), dict(exit_code=1),
                           dict(exit_code=False), dict(validation={'status': 'failed'})]:
                invalid = copy.deepcopy(self.suite); invalid['scenarios'][0].update(change)
                (root / 'suite-status.json').write_text(json.dumps(invalid), encoding='utf-8')
                with self.assertRaises(ValueError): summary.verify(root, self.environment)

    def test_changed_or_unlisted_archive_is_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = self.fixture(Path(tmp), self.suite)
            directory = root / summary.EXPECTED[0][0] / 'audio-false'
            (directory / 'runner.log').write_text('changed', encoding='utf-8')
            with self.assertRaises(ValueError): summary.verify(root, self.environment)
            self.fixture(root, self.suite)
            (directory / 'missing-from-hashes.json').write_text('{}', encoding='utf-8')
            with self.assertRaises(ValueError): summary.verify(root, self.environment)


if __name__ == '__main__':
    unittest.main()
