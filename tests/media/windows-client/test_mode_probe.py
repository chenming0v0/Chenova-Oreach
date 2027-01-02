# SPDX-License-Identifier: AGPL-3.0-only
"""候选探测来源与日志反例；输入为 Python mock，不执行 native。"""
from copy import deepcopy
from itertools import product
from pathlib import Path
import unittest
from check_mode_probe import (IMPLEMENTATION, HARDWARE_IMPLEMENTATION, SAMPLE_IMPLEMENTATION,
                              SAMPLE_SOURCE, MODES, verify_diagnostic, verify_sources)


def sample_result():
    return {'version': 1, 'probe_id': 1, 'process_id': 42, 'observed_monotonic_us': 100,
            'implementation': SAMPLE_IMPLEMENTATION, 'selection': 'auto', 'renderer_selection': 'auto',
            'sample_width': 1280, 'sample_height': 720, 'sample_fps': 60,
            'available': True, 'published_max_fps': 30, 'reason': '',
            'modes': [{'width': w, 'height': h, 'fps': fps, 'initialize_accepted': True,
                       'fps_configure_accepted': False, 'hardware': False, 'backend': 'SDL',
                       'reason': 'fps_not_validated_by_test_only'} for w, h, fps in MODES]}


def config_result():
    value = sample_result()
    value.update(version=2, implementation=IMPLEMENTATION, sample_source=SAMPLE_SOURCE,
                 fps_consumer='Pacer::initialize', throughput_measured=False, published_max_fps=144)
    for row in value['modes']:
        row.update(codec='h264', bit_depth=8, hdr=False, pull_ready=True, cleanup_completed=True,
                   fps_configure_accepted=True, reason='')
    return value


class DecoderModeProbeTests(unittest.TestCase):
    def test_real_source_contract(self):
        result = verify_sources(Path(__file__).resolve().parents[3])
        self.assertTrue(result['fps_configure_seam'])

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


class RealConfigProbeTests(unittest.TestCase):
    def test_sdl_failed_dependency_cleanup_preserves_existing_ownership(self):
        root = Path(__file__).resolve().parents[3]
        source = (root / 'engine/client/windows/native/mode_probe.cpp').read_text(encoding='utf-8')
        guard = source.split('class SdlSubsystem {', 1)[1].split('class ProbeGlobals', 1)[0]
        self.assertLess(guard.index('had_events_(SDL_WasInit(SDL_INIT_EVENTS) != 0)'),
                        guard.index('initialized_(SDL_InitSubSystem(flags) == 0)'))
        self.assertIn('if (initialized_) SDL_QuitSubSystem(flags_);', guard)
        self.assertIn('else if (!had_events_ && SDL_WasInit(SDL_INIT_EVENTS)) '
                      'SDL_QuitSubSystem(SDL_INIT_EVENTS);', guard)
        self.assertNotIn('SDL_Quit()', source)
        scenario = (root / 'tests/media/windows-client/mode_probe/cloud_main.cpp').read_text(encoding='utf-8')
        failure = scenario.split('Hint failure(SDL_HINT_VIDEODRIVER, "oreach-invalid-probe-driver");', 1)[1]
        self.assertLess(failure.index('clean();'), failure.index('const auto repeated = probe_decoder_modes();'))
        self.assertIn('repeated.reason == "sdl_video_initialization_failed"', failure)
        self.assertLess(failure.index('Repeated initialization failure retained SDL ownership'),
                        failure.index('const auto recovered = query();'))

    def test_full_configuration_is_distinct_from_throughput(self):
        result = verify_diagnostic(config_result(), require_software=True)
        self.assertEqual(result['configured_fps'], [30, 60, 90, 120, 144])
        self.assertTrue(result['fps_configure_evidence'])
        self.assertFalse(result['throughput_measured'])

    def test_all_32_candidate_outcomes_truncate_at_first_hole(self):
        for accepted in product((False, True), repeat=5):
            value = config_result()
            prefix = 0
            for index, success in enumerate(accepted):
                if not success:
                    value['modes'][index].update(initialize_accepted=False, pull_ready=False,
                        fps_configure_accepted=False, backend='', reason='decoder_or_renderer_initialization_failed')
                if all(accepted[:index + 1]):
                    prefix = MODES[index][2]
            value.update(available=bool(prefix), published_max_fps=prefix,
                         reason='' if accepted[0] else 'decoder_or_renderer_initialization_failed')
            self.assertEqual(verify_diagnostic(value)['published_max_fps'], prefix)
            if prefix != 144:
                inflated = deepcopy(value); inflated.update(available=True, published_max_fps=144)
                with self.assertRaises(AssertionError):
                    verify_diagnostic(inflated)

    def test_initialize_without_pull_or_cleanup_cannot_claim_configured(self):
        for field in ('initialize_accepted', 'pull_ready', 'cleanup_completed'):
            value = config_result(); value['modes'][2][field] = False
            with self.assertRaises(AssertionError):
                verify_diagnostic(value)
        value = config_result()
        value['modes'][2].update(pull_ready=False, fps_configure_accepted=False, reason='decoder_pull_not_ready')
        value['published_max_fps'] = 60
        verify_diagnostic(value)

    def test_full_tuple_and_source_consumers_are_required(self):
        for key, bad in [('version', 1), ('implementation', 'moonlight-ffmpeg-h264-auto-config-v1'),
                         ('sample_source', 'other-sample'), ('sample_fps', 120),
                         ('fps_consumer', 'testOnly'), ('throughput_measured', True)]:
            value = config_result(); value[key] = bad
            with self.assertRaises(AssertionError):
                verify_diagnostic(value)
        for key, bad in [('width', 1920), ('codec', 'hevc'), ('bit_depth', 10), ('hdr', True)]:
            value = config_result(); value['modes'][2][key] = bad
            with self.assertRaises(AssertionError):
                verify_diagnostic(value)

    def test_missing_duplicate_and_out_of_order_config_results_rejected(self):
        rows = config_result()['modes']
        for bad in (rows[:-1], rows[1:], rows[::-1], rows + [rows[0]]):
            value = config_result(); value['modes'] = bad
            with self.assertRaises(AssertionError):
                verify_diagnostic(value)

    def test_output_invalidation_and_renderer_error_close_envelope(self):
        value = config_result()
        value.update(available=False, published_max_fps=0, reason='desktop_output_changed_during_probe')
        self.assertFalse(verify_diagnostic(value)['available'])
        value = config_result()
        value['modes'][0].update(fps_configure_accepted=False, reason='probe_renderer_error')
        value.update(available=False, published_max_fps=0, reason='probe_renderer_error')
        self.assertFalse(verify_diagnostic(value)['available'])

    def test_software_evidence_requires_actual_backend_for_every_candidate(self):
        value = config_result(); value['modes'][3].update(hardware=True, backend='D3D11VA')
        verify_diagnostic(value)
        with self.assertRaises(AssertionError):
            verify_diagnostic(value, require_software=True)



def hardware_result(codec='hevc', width=1920, height=1080):
    value = config_result()
    sample = 'k_HEVCMainTestFrame' if codec == 'hevc' else 'k_AV1Main8TestFrame'
    value.update(version=3, implementation=HARDWARE_IMPLEMENTATION, codec=codec,
                 selection='force_hardware', sample_source=SAMPLE_SOURCE.rsplit(':', 1)[0] + ':' + sample)
    for row in value['modes']:
        row.update(codec=codec, width=width, height=height, hardware=True, backend='D3D11VA')
    return value


class HardwareCodecProbeTests(unittest.TestCase):
    def test_each_codec_has_its_own_eight_bit_sample_and_exact_size(self):
        for codec in ('hevc', 'av1'):
            result = verify_diagnostic(hardware_result(codec))
            self.assertEqual(result['codec'], codec)
            self.assertEqual(result['configured_fps'], [30, 60, 90, 120, 144])
            self.assertTrue(result['available'])
            self.assertFalse(result['throughput_measured'])

    def test_advanced_software_or_wrong_sample_cannot_claim_hardware(self):
        for codec in ('hevc', 'av1'):
            for key, bad in [('hardware', False), ('bit_depth', 10), ('hdr', True), ('width', 1280)]:
                value = hardware_result(codec); value['modes'][1][key] = bad
                with self.assertRaises(AssertionError):
                    verify_diagnostic(value)
            value = hardware_result(codec); value['sample_source'] = SAMPLE_SOURCE
            with self.assertRaises(AssertionError):
                verify_diagnostic(value)
            with self.assertRaises(AssertionError):
                verify_diagnostic(hardware_result(codec), require_software=True)

    def test_failed_exact_hardware_configuration_is_not_a_supported_mode(self):
        value = hardware_result()
        value['modes'][2].update(fps_configure_accepted=False,
                                reason='exact_hardware_decoder_configuration_failed')
        value['published_max_fps'] = 60
        result = verify_diagnostic(value)
        self.assertEqual(result['configured_fps'], [30, 60, 120, 144])
        self.assertEqual(result['published_max_fps'], 60)
        value['modes'][2]['fps_configure_accepted'] = True
        with self.assertRaises(AssertionError):
            verify_diagnostic(value)

    def test_formal_sink_preserves_selected_codec_on_rebuild(self):
        root = Path(__file__).resolve().parents[3]
        video = (root / 'engine/client/windows/native/moonlight_video.cpp').read_text(encoding='utf-8')
        for token in ('OREACH_MEDIA_CODEC_HEVC', 'OREACH_MEDIA_CODEC_AV1', 'f.bit_depth==8 && f.hdr==0',
                      'VIDEO_FORMAT_H265', 'VIDEO_FORMAT_AV1_MAIN8', 'StreamingPreferences::VDS_FORCE_HARDWARE',
                      'decoder_hardware_mode(*decoder', 'decoder=create();bridge_->requestIdr()'):
            self.assertIn(token, video)


if __name__ == '__main__':
    unittest.main(verbosity=2)
