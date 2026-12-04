# SPDX-License-Identifier: AGPL-3.0-only
"""离线合成文档只用于验证归档拒绝逻辑；不会标记任何 Android 运行成功。"""
from copy import deepcopy
import io
import json
from pathlib import Path
import tarfile
import tempfile
import unittest

import pip_evidence as evidence
from test_pip_pair import SOURCE, ATTEMPT


def documents(case='realSystemPipControl'):
    header = dict(attempt=ATTEMPT, case=evidence.CASES[case], binding=evidence.binding(SOURCE), sdk=34)
    ctx = dict(session_id='session', generation='7', media_id='10', profile_id='media75', authorization_generation='7',
               peer_device_id='client-device', peer_public_key='client-key', route_id='route', role='host')
    cctx = dict(ctx, role='client', peer_device_id='host-device', peer_public_key='host-key', media_id='11')
    ready = dict(deepcopy(header), status='ready', context=ctx)
    control = evidence.CASES[case] == 'control'
    client = dict(deepcopy(header), status='passed', context=cctx, activity='io.github.chenming0v0.oreach.android.MainActivity',
                  surface_id=20, native_owner='100', session_serial=1, view_identity=200, surface_identity=300,
                  input_before=control, input_restored_to=control, volume_before=43, volume_restored=43)
    for key in ('pip_input_disabled', 'mapper_released', 'pointer_capture_released', 'fullscreen_retained',
                'system_callback_entered', 'system_callback_restored'):
        client[key] = True
    client['release'] = {key: True for key in ('closed', 'surface_removed', 'rust_authorization_revoked', 'old_action_rejected')}
    client['samples'] = [dict(stage=stage, frame=index + 10, presented=index + 100, nonce=ATTEMPT, source='client_rendered_pixels',
                              context=deepcopy(cctx), same_activity=True, same_surface=True, same_native_owner=True,
                              **{key: client[key] for key in evidence.IDENTITY}) for index, stage in enumerate(evidence.STAGES)]
    if control:
        client['input_down'] = dict(ctx, attempt=ATTEMPT, id='down', source='AccessibilityInputBridge', pressed=True, active=True)
    client['input_released'] = dict(ctx, attempt=ATTEMPT, id='released', source='AccessibilityInputBridge', pressed=False, active=True)
    for key in ('input_down', 'input_released') if control else ('input_released',):
        client['fullscreen_' + key] = dict(client[key], id='fullscreen-' + client[key]['id'])
    client['network'] = dict(deepcopy(header), status='network-ready', bind_ip='10.0.2.16', uid=10123, activity='MainActivity')
    host = dict(deepcopy(header), status='passed', context=ctx, capture_id=30, audio_captured=48000,
                host_capture_released=True, client=deepcopy(client))
    return host, client, ready


class DocumentTests(unittest.TestCase):
    def validate(self, host, client, ready, case='realSystemPipControl'):
        return evidence.validate_documents(host, client, ready, case=case, attempt=ATTEMPT, expected=evidence.binding(SOURCE))

    def test_both_case_contracts_accept_consistent_fixtures(self):
        for case in evidence.CASES:
            with self.subTest(case=case):
                self.assertEqual(case, self.validate(*documents(case), case)['case'])

    def test_changed_owner_frames_preferences_or_release_are_rejected(self):
        changes = [
            (('binding', 'source_sha'), 'd' * 40), (('binding', 'run_attempt'), '2'),
            (('activity',), 'CloudMediaRouteActivity'), (('system_callback_entered',), False),
            (('samples', 1, 'surface_id'), 21), (('samples', 2, 'native_owner'), '101'),
            (('samples', 2, 'session_serial'), 2), (('samples', 1, 'frame'), 10),
            (('samples', 1, 'nonce'), 'old'), (('samples', 1, 'source'), 'host_fixture_metadata'),
            (('samples', 1, 'context', 'session_id'), 'another'), (('samples', 1, 'presented'), 100),
            (('input_restored_to',), False), (('volume_restored',), 100), (('mapper_released',), False),
            (('pointer_capture_released',), False), (('release', 'surface_removed'), False),
            (('release', 'rust_authorization_revoked'), False), (('input_released', 'pressed'), True),
        ]
        for path, value in changes:
            with self.subTest(path=path), self.assertRaises(ValueError):
                host, client, ready = documents()
                target = client
                for key in path[:-1]:
                    target = target[key]
                target[path[-1]] = value
                host['client'] = deepcopy(client)
                self.validate(host, client, ready)

    def test_watch_cannot_silently_restore_control(self):
        h, c, r = documents('realSystemPipWatch')
        c['input_restored_to'] = True; h['client'] = deepcopy(c)
        with self.assertRaises(ValueError):
            self.validate(h, c, r, 'realSystemPipWatch')

    def test_raw_junit_skip_and_failure_cannot_count_as_one_passing_test(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / 'instrumentation.txt'
            for suffix in ('', 'INSTRUMENTATION_STATUS_CODE: -3', 'INSTRUMENTATION_STATUS_CODE: -4',
                           'FAILURES!!!', 'Process crashed', 'INSTRUMENTATION_FAILED'):
                path.write_text('OK (1 test)\n' + suffix, encoding='utf-8')
                self.assertEqual(not suffix, evidence.junit_passed(path), suffix)
            path.write_text('OK (0 tests)\n', encoding='utf-8')
            self.assertFalse(evidence.junit_passed(path))

    def test_missing_stage_and_host_cleanup_fail(self):
        h, c, r = documents()
        c['samples'].pop(); h['client'] = deepcopy(c)
        with self.assertRaises(ValueError):
            self.validate(h, c, r)
        h, c, r = documents(); h['host_capture_released'] = False
        with self.assertRaises(ValueError):
            self.validate(h, c, r)

    def archives(self, root, fault=None):
        h, c, r = documents()
        definition = {'attempt': ATTEMPT, 'nonce': ATTEMPT, 'marker': [0, 0, 1, 1]}
        common = {'files/media-fixture/fixture.json': definition,
                  'files/media-fixture/pip-host-ready.json': r,
                  'files/media-fixture/pip-client-released.json': c}
        host = dict(common, **{f'files/media-evidence/app/system-pip-host-{ATTEMPT}.json': h,
            'files/media-fixture/identity.json': {'device_id': 'host-device', 'public_key': 'host-key'},
            'files/media-fixture/request-ready.json': dict(r, status='running', device_id='host-device')})
        client = dict(common, **{f'files/media-evidence/app/system-pip-client-{ATTEMPT}.json': c,
            'files/media-fixture/identity.json': {'device_id': 'client-device', 'public_key': 'client-key'},
            'files/media-fixture/pip-network-client.json': c['network'],
            'files/media-fixture/pip-network-ready.json': c['network']})
        for key in ('input_down', 'input_released', 'fullscreen_input_down', 'fullscreen_input_released'):
            probe = c[key]
            host[f"files/media-evidence/app/formal-probe-{ATTEMPT}-{probe['id']}.json"] = probe
        for stage in evidence.STAGES:
            client[f'files/media-evidence/app/pip-{stage}-{ATTEMPT}.png'] = b'\x89PNG\r\n\x1a\nfixture'
        if fault == 'missing_png':
            del client[f'files/media-evidence/app/pip-pip-{ATTEMPT}.png']
        if fault == 'release_transfer':
            host['files/media-fixture/pip-client-released.json'] = dict(c, attempt='old')
        if fault == 'wrong_peer':
            host['files/media-fixture/identity.json'] = {'device_id': 'other', 'public_key': 'other'}
        if fault == 'missing_probe':
            del host[f'files/media-evidence/app/formal-probe-{ATTEMPT}-released.json']
        for role, members in (('host', host), ('client', client)):
            with tarfile.open(root / f'{role}.tar', 'w') as archive:
                for name, value in members.items():
                    data = value if isinstance(value, bytes) else json.dumps(value).encode()
                    item = tarfile.TarInfo(name); item.size = len(data)
                    archive.addfile(item, io.BytesIO(data))
        return {'status': 'configured', 'cleanup_errors': [], 'probe': c['network'],
                'mappings': [{'guest_ip': '10.0.2.16', 'guest_port': 50000, 'runner_port': 48752, 'uid': 10123}]}

    def test_archives_require_both_peers_original_probes_and_every_stage_png(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for fault in (None, 'missing_png', 'release_transfer', 'wrong_peer', 'missing_probe', 'no_route'):
                with self.subTest(fault=fault):
                    network = self.archives(root, fault)
                    if fault == 'no_route':
                        network['mappings'] = []
                    def validate():
                        return evidence.validate_archives(root / 'host.tar', root / 'client.tar', [ATTEMPT],
                            case='realSystemPipControl', source=SOURCE, network=network)
                    if fault is None:
                        self.assertEqual('MainActivity', validate()['activity'])
                    else:
                        with self.assertRaises((ValueError, KeyError)):
                            validate()


if __name__ == '__main__':
    unittest.main()
