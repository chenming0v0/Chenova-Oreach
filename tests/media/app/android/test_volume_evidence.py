# SPDX-License-Identifier: AGPL-3.0-only
"""纯文件归档样本：测试接受/拒绝合同，不代表任何真实 Android 运行结果。"""
from copy import deepcopy
import hashlib
import io
import json
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest.mock import patch

import volume_evidence as evidence
from formal_evidence import CLIENT_STEPS, HOST_STEPS

SOURCE = {'source_sha': 'a' * 40, 'run_id': '312', 'run_attempt': '1',
          'app_apk_sha256': 'b' * 64, 'test_apk_sha256': 'c' * 64}
ATTEMPT = '00000000-0000-4000-8000-000000000312'


def documents(case):
    audio, view_only = evidence.CASES[case]
    header = {'schema_version': 1, 'case': case, 'attempt': ATTEMPT, 'binding': deepcopy(SOURCE),
              'audio_expected': audio, 'view_only': view_only}
    def context(host):
        return {'role': 'host' if host else 'client', 'profile_id': 'media75', 'session_id': 'session-312',
                'generation': '3', 'media_id': '7' if host else '2', 'authorization_generation': '3',
                'peer_public_key': 'client-key' if host else 'host-key',
                'peer_device_id': 'client-device' if host else 'host-device', 'route_id': 'route-fixture'}
    def ui(host):
        return {'root': 'PhoneApp', 'root_composed': True,
                'surface_path': 'PhoneApp/UiPhoneRemoteMount/PhoneRemoteScreen/AndroidMediaContent',
                'steps': [{'step': step, 'monotonic_ms': index} for index, step in enumerate(HOST_STEPS if host else CLIENT_STEPS[:7])],
                'operations': [({'operation': 'join_same_account', 'session_id': 'session-312'} if host else {'operation': 'connect'}),
                               {'operation': 'routes', 'available': [
                    {'route_id': 'route-fixture', 'profile_id': 'media75', 'grant': 'media_session', 'target_device_id': 'host-device'}]}],
                'surface_options': [{'session_id': 'session-312', 'generation': '3', 'native_input': not view_only}]}
    consent = {'sdk': 34, 'audio_requested': audio, 'audio_capture': audio, 'input_available': not view_only,
               'input_mappable': True, 'capture_width': 1080, 'display_width': 1080, 'capture_height': 1920, 'display_height': 1920}
    ready = dict(deepcopy(header), status='ready', context=context(True), consent=consent, capture_id=42,
                 audio_captured=48_000 if audio else 0, audio_source='android_playback_capture' if audio else 'none')
    samples = [{'requested': percent, 'confirmed': percent, 'volume_available': True, 'context': context(False),
                'played_before': index * 48_000, 'played_after': (index + 1) * 48_000,
                'started_ms': index * 1_100, 'finished_ms': index * 1_100 + 1_000}
               for index, percent in enumerate((0, 43, 100))] if audio else []
    client = dict(deepcopy(header), status='passed', context=context(False), host_context=context(True),
                  ui=ui(False), first_frame=1, surface_id=12, rust_client_authorized=True, default_volume=100,
                  presented_after=100, samples=samples, audio_played_before=0, audio_played_after=144_000 if audio else 0,
                  unavailable_rejected=True, stale_media_rejected=True, stale_generation_rejected=True,
                  offer={'session_id': 'session-312', 'generation': '3', 'media_id': '13',
                         'audio': {'modes': ['muted', 'stereo'] if audio else ['muted'], 'system_capture': audio},
                         'input': {key: not view_only for key in evidence.INPUT_KEYS}},
                  release={'authorization_released': True, 'surface_removed': True, 'closed': True, 'rust_client_revoked': True,
                           'set_volume_rejected': True, 'volume_available': False, 'volume': 100})
    host = dict(deepcopy(header), status='passed', context=context(True), ui=ui(True), capture_id=42, consent=consent,
                ready=ready, client_release=client, audio_captured_after=192_000 if audio else 0,
                stop={key: True for key in ('client_release_seen', 'authorization_released', 'closed', 'old_capture_rejected',
                                           'old_generation_input_rejected', 'ports_released', 'service_stopped')})
    for doc in (host, client):
        doc['snapshot_context'] = {key: doc['context'][key] for key in ('session_id', 'generation', 'media_id')}
        doc['snapshot_context']['wire_media_id'] = '13'
    return host, client, ready


def archive_files(host, client, ready):
    prefix = 'files/media-evidence/app/'
    fixtures = 'files/media-fixture/'
    def identity(host):
        return {'public_key': 'host-key' if host else 'client-key', 'device_id': 'host-device' if host else 'client-device'}
    shared = {fixtures + 'volume-host-ready.json': ready, fixtures + 'volume-client-released.json': client}
    h = dict(shared, **{prefix + f'session-volume-host-{ATTEMPT}.json': host,
                       fixtures + 'identity.json': identity(True),
                       fixtures + 'request-ready.json': dict(deepcopy(ready), status='running', device_id='host-device')})
    c = dict(shared, **{prefix + f'session-volume-user-path-{ATTEMPT}.json': client,
                       fixtures + 'identity.json': identity(False)})
    return deepcopy(h), deepcopy(c)


def write_tar(path, files):
    with tarfile.open(path, 'w') as archive:
        for name, doc in files.items():
            data = json.dumps(doc).encode()
            info = tarfile.TarInfo(name); info.size = len(data)
            archive.addfile(info, io.BytesIO(data))


class VolumeEvidenceFixtures(unittest.TestCase):
    def check_documents(self, docs, case):
        return evidence.validate_documents(*docs, case=case, attempt=ATTEMPT, expected_binding=SOURCE)

    def test_three_distinct_scenarios_accept_current_evidence(self):
        for case in evidence.CASES:
            with self.subTest(case=case):
                self.assertEqual('passed', self.check_documents(documents(case), case)['status'])

    def test_rejects_wrong_case_attempt_source_and_authorization(self):
        for case in evidence.CASES:
            for path, value in ((('case',), 'wrong-case'), (('attempt',), 'old-attempt'),
                                (('binding', 'run_attempt'), '2'), (('binding', 'source_sha'), 'd' * 40),
                                (('binding', 'app_apk_sha256'), 'd' * 64), (('status',), 'running'),
                                (('context', 'generation'), '2'), (('context', 'media_id'), '99'),
                                (('snapshot_context', 'generation'), '2'), (('snapshot_context', 'wire_media_id'), '99'),
                                (('offer', 'generation'), '2'), (('offer', 'media_id'), '99'),
                                (('host_context', 'generation'), '1'), (('rust_client_authorized',), False)):
                with self.subTest(case=case, path=path):
                    docs = documents(case)
                    target = docs[1]
                    for part in path[:-1]:
                        target = target[part]
                    target[path[-1]] = value
                    with self.assertRaises(ValueError):
                        self.check_documents(docs, case)

    def test_rejects_false_volume_playback_and_cleanup_success(self):
        for change in ('unchanged_volume', 'stalled_audio', 'short_audio', 'wrong_sample_generation', 'wrong_sample_media',
                       'release_not_revoked', 'surface_retained', 'volume_retained', 'host_ports_retained', 'missing_host_join'):
            with self.subTest(change=change):
                docs = documents('realSessionVolumeControl')
                host, client, _ = docs
                if change == 'unchanged_volume': client['samples'][0]['confirmed'] = 100
                elif change == 'stalled_audio': client['samples'][1]['played_after'] = client['samples'][1]['played_before']
                elif change == 'short_audio': client['samples'][0]['finished_ms'] = 10
                elif change == 'wrong_sample_generation': client['samples'][1]['context']['generation'] = '8'
                elif change == 'wrong_sample_media': client['samples'][1]['context']['media_id'] = '8'
                elif change == 'release_not_revoked': client['release']['rust_client_revoked'] = False
                elif change == 'surface_retained': client['release']['surface_removed'] = False
                elif change == 'volume_retained': client['release']['volume_available'] = True
                elif change == 'host_ports_retained': host['stop']['ports_released'] = False
                elif change == 'missing_host_join': host['ui']['operations'] = []
                with self.assertRaises(ValueError):
                    self.check_documents(docs, 'realSessionVolumeControl')

    def test_view_only_and_no_audio_require_actual_capabilities(self):
        for case in ('realSessionVolumeViewOnly', 'realSessionVolumeNoAudio'):
            for side in ('host', 'offer', 'sample'):
                with self.subTest(case=case, side=side):
                    docs = documents(case); host, client, _ = docs
                    if case.endswith('ViewOnly'):
                        if side == 'host': host['consent']['input_available'] = True
                        elif side == 'offer': client['offer']['input']['global_home'] = True
                        else: client['offer']['audio']['modes'] = ['muted']
                    else:
                        if side == 'host': host['consent']['audio_capture'] = True
                        elif side == 'offer': client['offer']['audio']['modes'].append('stereo')
                        else: client['audio_played_after'] = 1
                    with self.assertRaises(ValueError):
                        self.check_documents(docs, case)

    def test_archives_bind_actual_peers_and_transferred_documents(self):
        for case in evidence.CASES:
            with self.subTest(case=case), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp); host, client = archive_files(*documents(case))
                write_tar(root / 'host.tar', host); write_tar(root / 'client.tar', client)
                result = evidence.validate_archives(root / 'host.tar', root / 'client.tar', [ATTEMPT], case=case, source=SOURCE)
                self.assertEqual('passed', result['status'])
                for attempts in ([], [ATTEMPT, ATTEMPT], ['old-attempt']):
                    with self.assertRaises((ValueError, KeyError)):
                        evidence.validate_archives(root / 'host.tar', root / 'client.tar', attempts, case=case, source=SOURCE)

    def test_archives_reject_missing_files_failed_transfers_and_wrong_peer(self):
        case = 'realSessionVolumeControl'
        for fault in ('missing_client', 'missing_ready', 'wrong_peer', 'stale_release', 'changed_transfer', 'wrong_target'):
            with self.subTest(fault=fault), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp); host, client = archive_files(*documents(case))
                if fault == 'missing_client': del client[f'files/media-evidence/app/session-volume-user-path-{ATTEMPT}.json']
                elif fault == 'missing_ready': del client['files/media-fixture/volume-host-ready.json']
                elif fault == 'wrong_peer': client['files/media-fixture/identity.json']['public_key'] = 'old-key'
                elif fault == 'stale_release': host['files/media-fixture/volume-client-released.json']['attempt'] = 'old-attempt'
                elif fault == 'changed_transfer': client['files/media-fixture/volume-host-ready.json']['capture_id'] = 99
                elif fault == 'wrong_target': host['files/media-fixture/request-ready.json']['device_id'] = 'old-device'
                write_tar(root / 'host.tar', host); write_tar(root / 'client.tar', client)
                with self.assertRaises((ValueError, KeyError)):
                    evidence.validate_archives(root / 'host.tar', root / 'client.tar', [ATTEMPT], case=case, source=SOURCE)

    def test_manifest_hashes_actual_sources_and_supplied_package_files(self):
        root = Path(__file__).resolve().parents[4]
        with tempfile.TemporaryDirectory() as tmp:
            package = Path(tmp) / 'package-bytes.fixture'
            package.write_bytes(b'file-hash-fixture-only')
            source = evidence.source_manifest(root, {'GITHUB_SHA': SOURCE['source_sha'], 'GITHUB_RUN_ID': '312',
                                                    'GITHUB_RUN_ATTEMPT': '1'}, package, package)
            self.assertEqual(hashlib.sha256(package.read_bytes()).hexdigest(), source['app_apk_sha256'])
            self.assertEqual('1', source['run_attempt'])
            for name in ('tests/media/app/android/volume_pair.py', 'tests/media/app/android/cloud_pair.py',
                         'androidApp/src/androidTest/kotlin/io/github/chenming0v0/oreach/android/media/app/SessionVolumeUserPathTest.kt'):
                self.assertEqual(hashlib.sha256((root / name).read_bytes()).hexdigest(), source['files'][name])

    def test_suite_rechecks_source_manifest_exit_codes_and_validation(self):
        case = 'realSessionVolumeControl'
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp); host, client = archive_files(*documents(case))
            write_tar(root / 'host-files.tar', host); write_tar(root / 'client-files.tar', client)
            validated = evidence.validate_archives(root / 'host-files.tar', root / 'client-files.tar', [ATTEMPT], case=case, source=SOURCE)
            (root / 'volume-source.json').write_text(json.dumps(SOURCE))
            (root / 'volume-validation.json').write_text(json.dumps(validated))
            status = {'status': 'passed', 'case': case, 'audio_requested': True, 'view_only': False, 'test_error': None,
                      'collection_errors': [], 'secret_values_redacted_before_hashing': True,
                      'client_instrumentation_files': ['client-0-instrumentation.txt'], 'client_attempts': [ATTEMPT],
                      'collection_exit_codes': {'instrumentation_' + key: 0 for key in ('host-identity', 'client-identity', 'host-system', 'client-0')},
                      'volume_validation': validated}
            with patch.object(evidence, 'source_manifest', return_value=SOURCE):
                self.assertEqual(validated, evidence.validate_run(root, status, case=case, environment={}, app_apk='app', test_apk='test'))
                status['collection_exit_codes']['instrumentation_client-0'] = 1
                with self.assertRaises(ValueError):
                    evidence.validate_run(root, status, case=case, environment={}, app_apk='app', test_apk='test')
                status['collection_exit_codes']['instrumentation_client-0'] = 0
                (root / 'volume-validation.json').write_text('{}')
                with self.assertRaises(ValueError):
                    evidence.validate_run(root, status, case=case, environment={}, app_apk='app', test_apk='test')
            with patch.object(evidence, 'source_manifest', return_value=dict(SOURCE, run_attempt='2')), self.assertRaises(ValueError):
                evidence.validate_run(root, status, case=case, environment={}, app_apk='app', test_apk='test')


if __name__ == '__main__':
    unittest.main()
