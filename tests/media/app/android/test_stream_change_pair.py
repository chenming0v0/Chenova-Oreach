# SPDX-License-Identifier: AGPL-3.0-only
"""S1驱动、来源和归档的文件/mock回归；不设置CI标志，不执行设备或媒体。"""
from copy import deepcopy
import io
import json
from pathlib import Path
import tarfile
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
import zipfile

import cloud_pair
import stream_change_evidence as evidence
import stream_change_pair as pair
import stream_suite as suite
from instrumentation_contract import source_contract, PREFIX, check_test
from test_stream_configuration import transcript
from test_stream_change_evidence import fixture

SOURCE = dict(source_sha='1' * 40, run_id='1', run_attempt='2', app_apk_sha256='2' * 64, test_apk_sha256='3' * 64)
ENVIRONMENT = dict(GITHUB_SHA='1' * 40, GITHUB_RUN_ID='1', GITHUB_RUN_ATTEMPT='2')


def options(case=evidence.POSITIVE, **changes):
    values = dict(case=case, host='mock-host', client='mock-client', host_port=1, client_port=2,
                  audio=False, view_only=False, stop_phase='awaiting_receipts', revoke_stage='input_paused', stream_fps=30)
    values.update(changes)
    return SimpleNamespace(**values)


def archive(path, documents):
    with tarfile.open(path, 'w') as tar:
        for name, value in documents.items():
            content = value if isinstance(value, bytes) else json.dumps(value).encode()
            entry = tarfile.TarInfo(name); entry.size = len(content)
            tar.addfile(entry, io.BytesIO(content))


def archived_fixture(root, audio=True):
    host, client, trace, native = fixture()
    host['binding'] = client['binding'] = SOURCE
    for capture in host['captures']: capture.update(audio_capture=audio, audio_requested=audio)
    for status in client['statuses']: status['requested']['audio'] = 'stereo' if audio else 'muted'
    client['statistics'] = {'audio_frames_played': 48000 if audio else 0}
    samples = [dict(source='client_rendered_pixels', nonce='mock-only', frame_index=i+1, monotonic_ms=i*31000+1) for i in (0, 1)]
    client['samples'] = samples
    text = 'media-mock-only'
    rendered = dict(attempt='attempt', source='client_rendered_pixels', decode_source='moonlight_common_c',
                    nonce='mock-only', clicks=1, text_hash=evidence.java_hash(text), samples=samples)
    prefix = 'files/media-evidence/app/'
    h = {prefix + 'stream-change-host-attempt.json': host,
         prefix + 'capture-system-trace.jsonl': ('\n'.join(map(json.dumps, trace))+'\n').encode(),
         prefix + 'client-observation.json': rendered,
         prefix + 'host-observation.json': dict(nonce='mock-only', source='host_application_observation', clicks=1, text=text),
         prefix + 'host-statistics.json': dict(audio_frames_captured=48000 if audio else 0, audio_source='system_playback' if audio else 'none'),
         'files/media-fixture/request-ready.json': dict(attempt='attempt', case=evidence.POSITIVE, binding=SOURCE, stream_bitrate_kbps=8000, device_id='host-id'),
         'files/media-fixture/identity.json': dict(public_key='host-key', device_id='host-id')}
    c = {prefix + 'stream-change-client-attempt.json': client,
         prefix + 'stream-change-client-attempt.jsonl': ('\n'.join(map(json.dumps, client['statuses']))+'\n').encode(),
         'files/media-fixture/identity.json': dict(public_key='client-key', device_id='client-id')}
    return h, c, '\n'.join('OreachStreamTrace ' + json.dumps(e) for e in native)


class DriverTests(unittest.TestCase):
    def exercise(self, case, *, second=False, missing=False, wrong=False, fail=False):
        args = options(case, output=Path('mock-only'))
        attempts, launches, writes, checked = [], [], [], []
        tick = [0]
        class Process:
            returncode = 0
            def poll(self):
                tick[0] += 1
                return 0 if missing or tick[0] > 2 else None
            def wait(self, timeout): return self.returncode
        def launch(serial, selector, params, label, path):
            launches.append((serial, selector, params, label)); return Process()
        def read(serial, name):
            if name != 'request-ready.json': return dict(attempt='old-approval')
            if tick[0] == 0: return None
            return dict(attempt='second' if second and tick[0] == 2 else 'one', binding=SOURCE,
                        case=case, device_id='foreign' if wrong else 'host-id', stream_bitrate_kbps=8000)
        def verify(path, selector, code):
            checked.append(selector)
            if fail and selector == evidence.CLIENT_TESTS[case]: raise ValueError('mock failed client')
        with patch.object(pair, 'check_test', side_effect=verify), patch.object(pair.time, 'sleep'):
            pair.drive_pair(args, {}, dict(public_key='host-key', device_id='host-id'), dict(public_key='client-key'), SOURCE,
                launch=launch, read=read, write=lambda *a: writes.append(a), attempts=attempts)
        self.assertFalse(writes)
        self.assertEqual(attempts, ['one'])
        self.assertEqual(checked, [evidence.HOST_TESTS[case], evidence.CLIENT_TESTS[case]])
        self.assertEqual([entry[1] for entry in launches], checked)
        for entry in launches:
            self.assertEqual(entry[2]['streamFps'], '30')
            self.assertEqual(entry[2]['sourceSha'], SOURCE['source_sha'])
        return launches

    def test_all_three_cases_use_exactly_one_host_and_client(self):
        for case in evidence.CASES:
            with self.subTest(case=case): self.assertEqual(len(self.exercise(case)), 2)

    def test_extra_approval_missing_client_wrong_identity_and_failed_client_reject(self):
        for values in (dict(second=True), dict(missing=True), dict(wrong=True), dict(fail=True)):
            with self.subTest(values=values), self.assertRaises(ValueError): self.exercise(evidence.POSITIVE, **values)

    def test_s1_parameters_do_not_allow_view_only_or_fake_default_mode_stages(self):
        pair.validate_options(options())
        pair.validate_options(options(evidence.PROJECTION_STOP))
        pair.validate_options(options(evidence.PROJECTION_STOP, revoke_stage='attached', stream_fps=60))
        for args in (options(view_only=True), options(stream_fps=60), options(evidence.PROJECTION_STOP, audio=True),
                     options(evidence.PROJECTION_STOP, revoke_stage='attached'), options(evidence.PHASE_STOP, stop_phase='stable')):
            with self.assertRaises(ValueError): pair.validate_options(args)

    def test_hosted_guard_rejects_actual_local_environment(self):
        if pair.os.environ.get('GITHUB_ACTIONS') == 'true' and pair.os.environ.get('RUNNER_ENVIRONMENT') == 'github-hosted':
            return
        with self.assertRaises(RuntimeError): pair.require_hosted()

    def test_suite_preserves_original_three_and_appends_required_s1_stages(self):
        rows = suite.scenarios(SimpleNamespace(stop_phase=None, revoke_stage=None, stream_fps=30))
        self.assertEqual([(c,a) for c,a,_ in rows[:3]], list(suite.SCENARIOS))
        self.assertEqual(len(rows), 7)
        self.assertEqual([o['stop_phase'] for c,a,o in rows if c == evidence.PHASE_STOP], ['awaiting_receipts'])
        selected = suite.scenarios(SimpleNamespace(stop_phase=list(pair.STOP_PHASES), revoke_stage=None, stream_fps=30))
        self.assertEqual([o['stop_phase'] for c,a,o in selected if c == evidence.PHASE_STOP], list(pair.STOP_PHASES))
        self.assertEqual([(a,o['stream_fps']) for c,a,o in rows if c == evidence.POSITIVE], [(False,30),(True,30)])


class ArchiveTests(unittest.TestCase):
    def validate(self, change=None, audio=True):
        with tempfile.TemporaryDirectory(prefix='mock-s1-') as directory:
            root = Path(directory); h,c,native = archived_fixture(root,audio)
            if change: change(h,c)
            archive(root/'host.tar',h); archive(root/'client.tar',c)
            return evidence.validate_archives(root/'host.tar',root/'client.tar',['attempt'],case=evidence.POSITIVE,
                source=SOURCE,audio=audio,native_log=native)

    def test_both_audio_modes_require_full_archive_evidence(self):
        for audio in (False,True): self.assertEqual(self.validate(audio=audio)['stream_revisions'],[1,2,3])

    def test_raw_jsonl_and_identity_are_bound(self):
        for change in (
            lambda h,c:c.__setitem__('files/media-evidence/app/stream-change-client-attempt.jsonl',b'{}\n'),
            lambda h,c:c['files/media-fixture/identity.json'].update(public_key='foreign'),
            lambda h,c:h['files/media-fixture/request-ready.json'].update(attempt='other')):
            with self.assertRaises(ValueError): self.validate(change)

    def test_audio_and_input_evidence_cannot_be_replaced_by_applied(self):
        for change in (
            lambda h,c:h['files/media-evidence/app/host-statistics.json'].update(audio_frames_captured=0),
            lambda h,c:c['files/media-evidence/app/stream-change-client-attempt.json']['statistics'].update(audio_frames_played=0),
            lambda h,c:h['files/media-evidence/app/host-observation.json'].update(clicks=0)):
            with self.assertRaises(ValueError): self.validate(change)

    def test_projection_stop_requires_requested_prepared_stage(self):
        h,c,t,n = fixture()
        h.update(case='projection_stop',revoke_stage='input_paused'); c.update(case='projection_stop')
        c['statuses']=[dict(c['statuses'][0],outcome='failed',phase='stopping')]
        names=['get_media_projection_call','get_media_projection_return','create_virtual_display_call','create_virtual_display_return',
               'configure_return','prepared_configure_request','input_paused','projection_stop_call','projection_on_stop','capture_closed']
        trace=[dict(sequence=i+1,monotonic_ns=i+1,trace_id='trace',event=name) for i,name in enumerate(names)]
        trace[1]['projection_identity']=10; trace[3].update(virtual_display_identity=20,virtual_display_id=3)
        h['captures']=[]; h['initial']['system_trace']=deepcopy(trace[:4]); h['final']['system_trace']=deepcopy(trace)
        args=dict(case=evidence.PROJECTION_STOP,attempt='attempt',expected={},audio=False)
        self.assertEqual(evidence.validate_documents(h,c,trace,n,**args)['status'],'passed')
        with self.assertRaises(ValueError): evidence.validate_documents(h,c,trace,n,revoke_stage='attached',**args)
        trace[6]['event']='wrong'; h['final']['system_trace']=deepcopy(trace)
        with self.assertRaises(ValueError): evidence.validate_documents(h,c,trace,n,**args)

    def test_phase_stop_requires_matching_actual_pending_phase(self):
        h,c,t,n = fixture()
        h.update(case='phase_stop',stop_phase='awaiting_receipts'); c.update(case='phase_stop',stop_phase='awaiting_receipts')
        c['statuses']=[dict(c['statuses'][0],outcome='pending',phase='awaiting_receipts')]
        args=dict(case=evidence.PHASE_STOP,attempt='attempt',expected={},audio=False)
        self.assertEqual(evidence.validate_documents(h,c,t,n,**args)['status'],'passed')
        with self.assertRaises(ValueError): evidence.validate_documents(h,c,t,n,stop_phase='draining',**args)
        c['statuses'][0]['phase']='stable'
        with self.assertRaises(ValueError): evidence.validate_documents(h,c,t,n,**args)


class SourceTests(unittest.TestCase):
    def test_manifest_covers_actual_selectors_native_source_exports_and_lock(self):
        with tempfile.TemporaryDirectory(prefix='mock-apk-') as directory:
            apk=Path(directory)/'mock.apk'
            with zipfile.ZipFile(apk,'w') as zipped: zipped.writestr('lib/x86_64/libmock.so',b'not an executable; hash fixture only')
            source=evidence.source_manifest(evidence.ROOT,ENVIRONMENT,apk,apk)
            for case in evidence.CASES:
                for role,selectors in (('host',evidence.HOST_TESTS),('client',evidence.CLIENT_TESTS)):
                    contract=source['stream_change_tests'][case][role]
                    self.assertEqual(contract['count'],1)
                    self.assertEqual(set(contract['classes']),{PREFIX+selectors[case].split('#')[0]})
                    path=Path(directory)/(role+'-raw.txt'); path.write_text(transcript(contract))
                    self.assertEqual(check_test(path,selectors[case])['passed_count'],1)
            for name in ('engine/host/android/native/export.map','third_party/media/upstreams.lock.json',
                         'licenses/media/catalog.json','engine/client/android/src/stream_observation.rs',
                         'engine/ffi/src/android_assembly/runtime.rs','tests/media/app/android/cloud_pair.py'):
                self.assertIn(name,source['files'])
            self.assertIn('lib/x86_64/libmock.so',source['jni']['app'])

    def test_second_validation_reopens_raw_archives_and_exact_method_logs(self):
        with tempfile.TemporaryDirectory(prefix='mock-revalidation-') as directory:
            root=Path(directory); host,client,native=archived_fixture(root)
            archive(root/'host-files.tar',host); archive(root/'client-files.tar',client)
            (root/'host-logcat.txt').write_text(native)
            (root/'current-stream-source.json').write_text(json.dumps(SOURCE))
            selected={'host-identity-test.txt':'app.MediaClientUserPathTest#identity',
                      'client-identity-test.txt':'app.MediaClientUserPathTest#identity',
                      'host-instrumentation.txt':evidence.HOST_TESTS[evidence.POSITIVE],
                      'client-0-instrumentation.txt':evidence.CLIENT_TESTS[evidence.POSITIVE]}
            for name,selector in selected.items():
                (root/name).write_text(transcript(source_contract(selectors=(PREFIX+selector,))))
            result=evidence.validate_archives(root/'host-files.tar',root/'client-files.tar',['attempt'],case=evidence.POSITIVE,
                source=SOURCE,audio=True,native_log=native)
            validation=root/'current-stream-validation.json'; validation.write_text(json.dumps(result))
            status=dict(status='passed',case=evidence.POSITIVE,view_only=False,test_error=None,collection_errors=[],
                secret_values_redacted_before_hashing=True,current_stream_options=dict(stop_phase='awaiting_receipts',revoke_stage='input_paused',stream_fps=30),
                client_instrumentation_files=['client-0-instrumentation.txt'],client_attempts=['attempt'],audio_requested=True,
                collection_exit_codes={'instrumentation_'+name:0 for name in ('host-identity','client-identity','host-system','client-0')},
                current_stream_validation=result)
            def validate():
                return evidence.validate_run(root,status,case=evidence.POSITIVE,environment=ENVIRONMENT,app_apk=None,test_apk=None)
            with patch.object(evidence,'source_manifest',return_value=SOURCE):
                self.assertEqual(validate(),result)
                validation.write_text(json.dumps({'status':'passed'}))
                with self.assertRaisesRegex(ValueError,'revalidation differs'): validate()
                validation.write_text(json.dumps(result))
                raw=root/'client-0-instrumentation.txt'; raw.write_text(raw.read_text().replace('STATUS_CODE: 0','STATUS_CODE: -3'))
                with self.assertRaisesRegex(ValueError,'instrumentation contract'): validate()

    def test_second_validation_rejects_source_drift_before_reading_archives(self):
        with tempfile.TemporaryDirectory(prefix='mock-source-') as directory:
            root=Path(directory); (root/'current-stream-source.json').write_text(json.dumps(dict(SOURCE,source_sha='9'*40)))
            status=dict(status='passed',case=evidence.POSITIVE,view_only=False,test_error=None,collection_errors=[],
                secret_values_redacted_before_hashing=True,current_stream_options=dict(stop_phase='awaiting_receipts',revoke_stage='input_paused',stream_fps=30))
            with patch.object(evidence,'source_manifest',return_value=SOURCE), patch.object(evidence,'validate_archives') as validator:
                with self.assertRaisesRegex(ValueError,'source/run/APK/JNI'):
                    evidence.validate_run(root,status,case=evidence.POSITIVE,environment=ENVIRONMENT,app_apk=None,test_apk=None)
                validator.assert_not_called()


if __name__ == '__main__': unittest.main(verbosity=2)
