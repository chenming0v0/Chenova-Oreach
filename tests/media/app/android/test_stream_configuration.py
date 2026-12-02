# SPDX-License-Identifier: AGPL-3.0-only
"""374纯文件/内存反例；所有样本为mock，不生成Android运行通过报告。"""
from copy import deepcopy
import json
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch

import stream_evidence as evidence
import stream_pair
from instrumentation_contract import ROOT, PREFIX, CLASSES, source_contract, parse_instrumentation, check_test


def transcript(contract):
    lines = []
    for name, methods in contract['classes'].items():
        for method in methods:
            for code in (1, 0):
                lines += [f'INSTRUMENTATION_STATUS: class={name}', f'INSTRUMENTATION_STATUS: test={method}',
                          f'INSTRUMENTATION_STATUS: numtests={contract["count"]}', f'INSTRUMENTATION_STATUS_CODE: {code}']
    return '\n'.join(lines + [f'OK ({contract["count"]} tests)', 'INSTRUMENTATION_CODE: -1']) + '\n'


class SourceAndExecutionTests(unittest.TestCase):
    def test_selected_classes_include_original_and_configuration_methods(self):
        contract = source_contract()
        for name, count in (('AndroidStreamConfigurationTest', 7), ('host.StreamConfigurationHostTest', 2), ('host.DisplayInputGeometryTest', 4)):
            self.assertEqual(len(contract['classes'][PREFIX + name]), count)
        self.assertNotIn(PREFIX + 'StreamConfigurationClientSystemTest', contract['classes'])
        self.assertEqual(set(contract['classes']), set(CLASSES))
        self.assertFalse(parse_instrumentation(transcript(contract), '', 0, contract)['problems'])

    def test_existing_class_extension_is_counted_and_duplicate_class_rejected(self):
        original = source_contract()
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for relative in original['source_hashes']:
                target = root / relative; target.parent.mkdir(parents=True, exist_ok=True); shutil.copyfile(ROOT / relative, target)
            path = next((root / 'androidApp').rglob('CloudUiSearchTest.kt'))
            text = path.read_text(encoding='utf-8')
            index = text.rindex('}')
            path.write_text(text[:index] + '@Test fun extraSourceMethod() {}\n' + text[index:], encoding='utf-8')
            self.assertEqual(source_contract(root)['count'], original['count'] + 1)
            shutil.copyfile(path, path.with_name('Duplicate.kt'))
            with self.assertRaisesRegex(ValueError, 'duplicate test class'):
                source_contract(root)

    def test_skip_failure_wrong_method_duplicate_missing_and_wrong_count_fail(self):
        contract = source_contract(selectors=(PREFIX + evidence.HOST_TESTS[evidence.FORMAL_CASE],))
        text = transcript(contract)
        variants = [text.replace('STATUS_CODE: 0', 'STATUS_CODE: ' + str(code)) for code in (-1, -2, -3, -4)]
        variants += [text.replace('realFormalConfigurationAndRestart', 'unrelated'), text + text,
                     text.replace('numtests=1', 'numtests=2'), text.split('INSTRUMENTATION_STATUS_CODE: 0')[0], 'OK (1 test)\n']
        for variant in variants:
            with self.subTest(sample=variant[-80:]):
                self.assertTrue(parse_instrumentation(variant, '', 0, contract)['problems'])
        self.assertTrue(parse_instrumentation(text, '', 1, contract)['problems'])

    def test_system_file_methods_are_selected_exactly(self):
        for selectors in (evidence.HOST_TESTS, evidence.CLIENT_TESTS):
            for method in selectors.values():
                contract = source_contract(selectors=(PREFIX + method,))
                self.assertEqual(contract['count'], 1)
                with tempfile.TemporaryDirectory() as temp:
                    path = Path(temp) / 'raw.txt'; path.write_text(transcript(contract))
                    self.assertEqual(check_test(path, method)['passed_count'], 1)
                    path.write_text(transcript(contract).replace('STATUS_CODE: 0', 'STATUS_CODE: -3'))
                    with self.assertRaises(ValueError):
                        check_test(path, method)
                    self.assertIn('<failure', path.with_suffix('.xml').read_text())


TRACE_ID = '34343434-3434-4343-8343-343434343434'


def call_fixture(stopped=False):
    events = [('get_media_projection_call', {}), ('get_media_projection_return', {'projection_identity': 11}),
              ('bootstrap', {'configured': True, 'stream_accepted': False, 'config_revision': 1, 'width': 1280,
                             'height': 720, 'fps': 30, 'encoder_bitrate_kbps': 8000, 'encoder_instance': 4}),
              ('create_virtual_display_call', {}), ('create_virtual_display_return', {'virtual_display_identity': 22, 'virtual_display_id': 3}),
              ('input_paused', {})]
    if stopped:
        events += [('projection_stop_call', {}), ('projection_on_stop', {})]
    events += [('capture_closed', {})]
    entries = [dict(values, trace_id=TRACE_ID, event=event, sequence=i + 1, monotonic_ns=100 + i) for i, (event, values) in enumerate(events)]
    observed = {'capture_trace_id': TRACE_ID, 'projection_identity': 11, 'initial_virtual_display_identity': 22,
                'initial_virtual_display_id': 3, 'bootstrap_encoder_instance': 4, 'system_trace': deepcopy(entries)}
    return observed, entries


class TraceTests(unittest.TestCase):
    def validate(self, observed, entries):
        class Archive:
            def read(self, name):
                return ('\n'.join(json.dumps(e) for e in entries) + '\n').encode()
        return evidence.raw_trace(Archive(), observed)

    def test_actual_call_trace_required_and_counts_not_taken_from_snapshot(self):
        observed, entries = call_fixture()
        self.assertEqual(len(self.validate(observed, entries)), len(entries))
        for name in ('get_media_projection_call', 'create_virtual_display_call', 'bootstrap'):
            changed = deepcopy(entries)
            next(e for e in changed if e['event'] == name)['event'] = 'unrelated'
            observed['system_trace'] = deepcopy(changed)
            with self.subTest(name=name), self.assertRaises(ValueError):
                self.validate(observed, changed)

    def test_late_attach_after_framework_stop_fails(self):
        observed, entries = call_fixture(True)
        entries.append(dict(trace_id=TRACE_ID, event='attached', sequence=len(entries) + 1, monotonic_ns=999))
        observed['system_trace'] = deepcopy(entries)
        with self.assertRaisesRegex(ValueError, 'revived'):
            self.validate(observed, entries)

    def test_reused_system_owner_and_missing_trace_sequence_fail(self):
        observed, entries = call_fixture()
        observed['projection_identity'] = 99
        with self.assertRaisesRegex(ValueError, 'Projection object'):
            self.validate(observed, entries)
        observed, entries = call_fixture(); entries[1]['sequence'] += 1
        with self.assertRaisesRegex(ValueError, 'sequence'):
            self.validate(observed, entries)

    def test_rtsp_requires_this_capture_and_one_acceptance(self):
        text = 'I OreachStreamTrace: ' + json.dumps({'event': 'rtsp_accepted', 'capture_trace_id': TRACE_ID, 'encoder_bitrate_kbps': 8320})
        self.assertEqual(evidence.native_trace(text, TRACE_ID)['encoder_bitrate_kbps'], 8320)
        for bad in ('', text + '\n' + text, text.replace(TRACE_ID, 'other')):
            with self.assertRaises(ValueError):
                evidence.native_trace(bad, TRACE_ID)


class OrchestrationTests(unittest.TestCase):
    def exercise(self, case, fail_client=False, missing=False):
        from types import SimpleNamespace
        args = SimpleNamespace(case=case, host='host', client='client', host_port=1, client_port=2, audio=False, output=Path('mock-only'))
        source = dict(source_sha='1' * 40, run_id='1', run_attempt='2', app_apk_sha256='2' * 64, test_apk_sha256='3' * 64)
        attempts, launches, writes = [], [], []
        budgets = [8000, 14000] if case == evidence.FORMAL_CASE else [14000]
        tick = [0]
        class Process:
            returncode = 0
            def poll(self):
                tick[0] += 1
                return 0 if missing or tick[0] > len(budgets) * 2 else None
            def wait(self, timeout):
                return self.returncode
        def launch(serial, selector, params, label, path):
            launches.append((serial, selector, params, label))
            return Process()
        def read(serial, name):
            if name != 'request-ready.json':
                return {'attempt': 'stale-previous-approval'}
            if tick[0] == 0:
                return None
            index = (tick[0] - 1) // 2
            return {'attempt': f'mock-{index}', 'binding': source, 'case': case, 'device_id': 'host-id', 'stream_bitrate_kbps': budgets[index]}
        def checked(path, selector, code):
            if fail_client and 'client-0' in str(path):
                raise ValueError('actual client did not pass')
        with patch.object(stream_pair, 'check_test', side_effect=checked), patch.object(stream_pair.time, 'sleep'):
            stream_pair.run_pair(args, {}, {'public_key': 'host-key', 'device_id': 'host-id'}, {'public_key': 'client-key'}, source,
                launch=launch, read=read, write=lambda *a: writes.append(a), attempts=attempts)
        self.assertFalse(writes, '旧attempt文件不得转交到新会话')
        return attempts, launches

    def test_full_formal_rounds_use_distinct_approvals_and_exact_budgets(self):
        attempts, launches = self.exercise(evidence.FORMAL_CASE)
        self.assertEqual(attempts, ['mock-0', 'mock-1'])
        self.assertEqual([l[2]['streamBitrateKbps'] for l in launches if l[0] == 'client'], ['8000', '14000'])

    def test_system_stop_has_one_reachable_same_mode_client(self):
        attempts, launches = self.exercise(evidence.STOP_CASE)
        self.assertEqual(len(attempts), 1)
        self.assertEqual(launches[0][2]['revokeStage'], 'input_paused')
        self.assertEqual(launches[1][2]['streamFps'], '30')
        self.assertEqual(launches[1][2]['expectNoMedia'], 'true')

    def test_failed_or_missing_client_cannot_be_reported_as_success(self):
        for missing, fail in ((True, False), (False, True)):
            with self.subTest(missing=missing), self.assertRaises(ValueError):
                self.exercise(evidence.FORMAL_CASE, missing=missing, fail_client=fail)


class PositiveEvidenceTests(unittest.TestCase):
    def fixture(self, audio=False):
        attempt, budget = 'mock-approval', 14000
        bound = {'source_sha': '1' * 40, 'run_id': '1', 'run_attempt': '1',
                 'app_apk_sha256': '2' * 64, 'test_apk_sha256': '3' * 64}
        observed, entries = call_fixture()
        entries.pop()
        actual = dict(configured=True, stream_accepted=True, config_revision=2, width=1280, height=720,
                      fps=30, encoder_bitrate_kbps=12800, encoder_instance=4, encoder_name='mock-codec',
                      first_idr_pts_us=100, first_idr_monotonic_ns=1000, max_fps_to_encoder=30)
        entries.insert(-1, dict(event='configure_request', encoder_bitrate_kbps=12800))
        entries += [dict(actual, event='configure_return'), dict(event='capture_closed')]
        for i, entry in enumerate(entries):
            entry.update(sequence=i + 1, monotonic_ns=100 + i, trace_id=TRACE_ID)
        observed.update(system_trace=deepcopy(entries), capture_id=5, attempt=attempt, binding=bound,
                        virtual_display_identity=22, virtual_display_id=3, requested_budget_kbps=budget,
                        audio_capture=audio, audio_requested=audio, stream=actual, mode_evidence=[],
                        context={'session_id': 'mock-session', 'media_id': 7, 'generation': 1},
                        statistics={'audio_frames_captured': 48000 if audio else 0, 'audio_source': 'system_playback' if audio else 'none'})
        preference = dict(revision=1, width=1280, height=720, fps=30, bitrate_kbps=budget)
        client = dict(attempt=attempt, binding=bound, case=evidence.FORMAL_CASE, status='passed',
                      context={'session_id': 'mock-session', 'media_id': 9, 'generation': 1}, confirmed=None,
                      unsupported=True, surface_before=8, surface_after=8, surface_registered=True,
                      presented_before=10, presented_after=30, requested=deepcopy(preference),
                      submitted_before=deepcopy(preference), submitted_after=deepcopy(preference),
                      next=dict(preference, revision=2, bitrate_kbps=8000),
                      negative_scenario='unsupported_configuration_keeps_stream',
                      rejected_preference=dict(preference, fps=240, quality_preset=None),
                      unsupported_reason=evidence.UNSUPPORTED_MODE_REASON,
                      attempt_revision_before=1, attempt_revision_after=1,
                      stream_revision_before='1', stream_revision_after='1')
        client['context_after'] = deepcopy(client['context'])
        formal = dict(context={'session_id': 'mock-session'}, surface_id=8,
                      stream={'statistics': {'audio_frames_played': 48000 if audio else 0}})
        docs = {f'stream-configuration-{attempt}-{stage}.json': deepcopy(observed) for stage in ('prepared', 'streaming', 'closed')}
        docs[f'stream-configuration-client-{attempt}.json'] = client
        docs[f'formal-client-{attempt}.json'] = formal
        native = dict(event='rtsp_accepted', capture_trace_id=TRACE_ID, media_id=7, generation=1,
                      width=1280, height=720, fps=30, encoder_bitrate_kbps=12800, config_revision=2, prepare_display_calls=2)
        return attempt, budget, bound, docs, entries, native

    def validate(self, fixture, audio=False):
        attempt, budget, bound, docs, entries, native = fixture
        class Archive:
            def json(self, name):
                return docs[name]
            def read(self, name):
                return ('\n'.join(json.dumps(e) for e in entries) + '\n').encode()
        return evidence.positive_round(Archive(), Archive(), attempt, budget, audio, bound,
                                       'I OreachStreamTrace: ' + json.dumps(native))

    def test_consistent_mock_contract_accepts_both_audio_modes(self):
        for audio in (False, True):
            self.assertEqual(self.validate(self.fixture(audio), audio)['requested_budget_kbps'], 14000)

    def test_finite_catalog_matches_policy_and_rejects_every_legal_candidate(self):
        policy = (ROOT / 'app/src/commonMain/kotlin/io/github/chenming0v0/oreach/domain/StreamConfigurationPolicy.kt').read_text(encoding='utf-8')
        self.assertIn('val framesPerSecond = listOf(30, 60, 90, 120, 144)', policy)
        self.assertIn('value.mode !in modes -> "' + evidence.UNSUPPORTED_MODE_REASON + '"', policy)
        for width, height, fps in evidence.CANDIDATE_MODES:
            fixture = self.fixture()
            fixture[3]['stream-configuration-client-mock-approval.json']['rejected_preference'].update(width=width, height=height, fps=fps)
            with self.subTest(fps=fps), self.assertRaisesRegex(ValueError, 'out-of-catalog'):
                self.validate(fixture)

    def test_disabled_platform_missing_status_and_legacy_reasons_cannot_pass_s0(self):
        for reason in ('', '当前平台尚未开放当前流切换，可保存用于下次连接', '当前流尚未取得可切换的会话信息', 'peer_unsupported'):
            fixture = self.fixture()
            fixture[3]['stream-configuration-client-mock-approval.json']['unsupported_reason'] = reason
            with self.subTest(reason=reason), self.assertRaisesRegex(ValueError, 'finite-catalog'):
                self.validate(fixture)

    def test_complete_rejected_preference_is_required(self):
        for field in ('revision', 'width', 'height', 'fps', 'bitrate_kbps', 'quality_preset'):
            fixture = self.fixture()
            del fixture[3]['stream-configuration-client-mock-approval.json']['rejected_preference'][field]
            with self.subTest(field=field), self.assertRaisesRegex(ValueError, 'incomplete'):
                self.validate(fixture)
        fixture = self.fixture()
        fixture[3]['stream-configuration-client-mock-approval.json']['rejected_preference']['bitrate_kbps'] = 30000
        with self.assertRaisesRegex(ValueError, 'actual request'):
            self.validate(fixture)

    def test_rejection_cannot_change_target_attempt_revision_or_submitted_preference(self):
        for field in ('context_after', 'submitted_after', 'attempt_revision_after', 'stream_revision_after'):
            fixture = self.fixture()
            client = fixture[3]['stream-configuration-client-mock-approval.json']
            if field == 'context_after': client[field]['media_id'] = 999
            elif field == 'submitted_after': client[field]['bitrate_kbps'] = 8000
            else: client[field] = 2
            with self.subTest(field=field), self.assertRaises(ValueError):
                self.validate(fixture)

    def test_codec_must_equal_rtsp_not_just_be_less_than_budget(self):
        fixture = self.fixture()
        current = fixture[3]['stream-configuration-mock-approval-streaming.json']['stream']
        current['encoder_bitrate_kbps'] = 9999
        self.assertTrue(0 < current['encoder_bitrate_kbps'] < 14000 and current['encoder_bitrate_kbps'] != 8000)
        with self.assertRaisesRegex(ValueError, 'normalized RTSP'):
            self.validate(fixture)

    def test_old_attempt_replaced_surface_no_idr_and_stalled_frames_are_rejected(self):
        for key, value in (('attempt', 'old'), ('surface_after', 99), ('presented_after', 10), ('unsupported', False)):
            fixture = self.fixture()
            fixture[3]['stream-configuration-client-mock-approval.json'][key] = value
            with self.subTest(field=key), self.assertRaises(ValueError):
                self.validate(fixture)
        fixture = self.fixture()
        fixture[3]['stream-configuration-mock-approval-streaming.json']['stream']['first_idr_pts_us'] = 0
        with self.assertRaisesRegex(ValueError, 'IDR'):
            self.validate(fixture)

    def test_source_revision_and_real_audio_observations_are_required(self):
        fixture = self.fixture()
        fixture[3]['stream-configuration-client-mock-approval.json']['requested']['revision'] = 0
        with self.assertRaisesRegex(ValueError, 'frozen client'):
            self.validate(fixture)
        fixture = self.fixture(True)
        fixture[3]['formal-client-mock-approval.json']['stream']['statistics']['audio_frames_played'] = 0
        with self.assertRaisesRegex(ValueError, 'stereo'):
            self.validate(fixture, True)


if __name__ == '__main__':
    unittest.main()
