# SPDX-License-Identifier: AGPL-3.0-only
"""候选探测来源与日志反例；输入为 Python mock，不执行 native。"""
from copy import deepcopy
from pathlib import Path
import unittest
from check_mode_probe import IMPLEMENTATION, MODES, verify_diagnostic, verify_sources


def sample_result():
    return {'version': 1, 'probe_id': 1, 'process_id': 42, 'observed_monotonic_us': 100,
            'implementation': IMPLEMENTATION, 'selection': 'auto', 'renderer_selection': 'auto',
            'sample_width': 1280, 'sample_height': 720, 'sample_fps': 60,
            'available': True, 'published_max_fps': 30, 'reason': '',
            'modes': [{'width': w, 'height': h, 'fps': fps, 'initialize_accepted': True,
                       'fps_configure_accepted': False, 'hardware': False, 'backend': 'SDL',
                       'reason': 'fps_not_validated_by_test_only'} for w, h, fps in MODES]}


class DecoderModeProbeTests(unittest.TestCase):
    def test_real_source_contract(self):
        result = verify_sources(Path(__file__).resolve().parents[3])
        self.assertFalse(result['fps_configure_evidence'])

    def test_every_sample_can_pass_without_high_frame_rate_evidence(self):
        result = verify_diagnostic(sample_result(), require_software=True)
        self.assertEqual(result['initialized_fps'], [30, 60, 90, 120, 144])
        self.assertEqual(result['published_max_fps'], 30)
        self.assertFalse(result['fps_configure_evidence'])

    def test_missing_duplicate_and_reordered_candidates_rejected(self):
        for rows in (sample_result()['modes'][:-1], sample_result()['modes'][1:],
                     sample_result()['modes'][::-1], sample_result()['modes'] + [sample_result()['modes'][0]]):
            value = sample_result(); value['modes'] = rows
            with self.assertRaises(AssertionError):
                verify_diagnostic(value)

    def test_old_foreign_source_and_inflated_envelope_rejected(self):
        for key, bad in [('implementation', 'moonlight-ffmpeg-h264'), ('version', 0),
                         ('implementation', 'foreign-finite-probe'), ('selection', 'software'),
                         ('published_max_fps', 144), ('published_max_fps', 2147483647)]:
            value = sample_result(); value[key] = bad
            with self.assertRaises(AssertionError):
                verify_diagnostic(value)

    def test_fps_acceptance_cannot_be_inferred_from_initialization(self):
        for index in range(5):
            value = sample_result(); value['modes'][index]['fps_configure_accepted'] = True
            with self.assertRaises(AssertionError):
                verify_diagnostic(value)

    def test_high_candidate_failure_keeps_only_default(self):
        value = sample_result()
        failed = value['modes'][2]
        failed.update(initialize_accepted=False, hardware=False, backend='', reason='decoder_or_renderer_initialization_failed')
        result = verify_diagnostic(value)
        self.assertEqual(result['initialized_fps'], [30, 60, 120, 144])
        self.assertEqual(result['published_max_fps'], 30)
        with self.assertRaises(AssertionError):
            verify_diagnostic(value, require_software=True)

    def test_default_failure_cannot_be_replaced_by_later_success(self):
        value = sample_result()
        value['modes'][0].update(initialize_accepted=False, hardware=False, backend='', reason='decoder_probe_exception')
        with self.assertRaises(AssertionError):
            verify_diagnostic(value)
        value.update(available=False, published_max_fps=0, reason='decoder_probe_exception')
        self.assertFalse(verify_diagnostic(value)['available'])

    def test_output_changed_invalidates_even_successful_samples(self):
        value = sample_result()
        value.update(available=False, published_max_fps=0, reason='desktop_output_changed_during_probe')
        self.assertFalse(verify_diagnostic(value)['available'])
        stale = deepcopy(value); stale.update(available=True, published_max_fps=30)
        with self.assertRaises(AssertionError):
            verify_diagnostic(stale)

    def test_hardware_must_follow_success_and_cannot_pass_software_evidence(self):
        value = sample_result(); value['modes'][0].update(hardware=True, backend='D3D11VA')
        verify_diagnostic(value)
        with self.assertRaises(AssertionError):
            verify_diagnostic(value, require_software=True)
        value['modes'][0]['initialize_accepted'] = False
        with self.assertRaises(AssertionError):
            verify_diagnostic(value)


if __name__ == '__main__':
    unittest.main(verbosity=2)
