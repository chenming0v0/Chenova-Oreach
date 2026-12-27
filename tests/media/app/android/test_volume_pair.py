# SPDX-License-Identifier: AGPL-3.0-only
"""纯内存编排回归：使用注入的假进程和文件读写，不启动 adb 或伪造云环境。"""
from copy import deepcopy
from pathlib import Path
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import volume_pair
from volume_evidence import CASES, binding

SOURCE = {'source_sha': 'a' * 40, 'run_id': '312', 'run_attempt': '1',
          'app_apk_sha256': 'b' * 64, 'test_apk_sha256': 'c' * 64}
ATTEMPT = '00000000-0000-4000-8000-000000000312'


class Process:
    def __init__(self):
        self.returncode = None

    def poll(self):
        return self.returncode


class PairFixtures(unittest.TestCase):
    def execute(self, case='realSessionVolumeControl', fault=None):
        audio, view_only = CASES[case]
        args = SimpleNamespace(case=case, audio=audio, view_only=view_only, host='host', client='client',
                               host_port=48751, client_port=48752, output=Path('fixture-only'))
        header = {'schema_version': 1, 'case': case, 'attempt': ATTEMPT, 'audio_expected': audio,
                  'view_only': view_only, 'binding': binding(SOURCE)}
        request = dict(deepcopy(header), status='running', device_id='host-device')
        ready = dict(deepcopy(header), status='ready')
        released = dict(deepcopy(header), status='passed', release={'closed': True, 'authorization_released': True})
        if fault == 'wrong_target':
            request['device_id'] = 'old-host'
        if fault == 'wrong_request_binding':
            request['binding']['run_attempt'] = '2'
        if fault == 'wrong_release_attempt':
            released['attempt'] = 'old-attempt'
        if fault == 'wrong_ready_attempt':
            ready['attempt'] = 'old-attempt'
        if fault == 'missing_release':
            released = None
        if fault == 'failed_release':
            released['status'] = 'running'
        if fault == 'not_released':
            released['release']['closed'] = False
        self.events, self.launches = [], []
        host, client = Process(), Process()
        self.attempts = []
        now = [0.0]

        def launch(serial, method, params, label, path):
            self.launches.append((serial, method, params, label))
            self.events.append(('launch', serial))
            if label == 'host-system' and fault in ('early_host', 'host_failure', 'host_nonzero'):
                host.returncode = 7 if fault == 'host_nonzero' else 0
            return host if serial == 'host' else client

        def read(serial, name):
            self.events.append(('read', serial, name))
            if name == 'request-ready.json':
                return request
            if name == 'volume-host-ready.json':
                return ready
            if name == 'volume-client-released.json':
                self.assertEqual(0, client.returncode)
                return released
            self.fail('旧像素或 peer-command 协议不应进入音量场景：' + name)

        def write(serial, name, doc):
            self.events.append(('write', serial, name))
            if name == 'volume-host-ready.json':
                self.assertEqual('client', serial)
                if fault != 'client_hangs':
                    client.returncode = 5 if fault == 'client_nonzero' else 0
            elif name == 'volume-client-released.json':
                self.assertEqual('host', serial)
                self.assertEqual(0, client.returncode)
                self.assertTrue(doc['release']['authorization_released'])
                host.returncode = 0
            else:
                self.fail('unexpected transfer: ' + name)

        def passed(path):
            self.events.append(('passed', path.name))
            return not ((fault == 'client_failure' and path.name.startswith('client-')) or
                        (fault == 'host_failure' and path.name.startswith('host-')))

        def sleep(_):
            now[0] += 61

        with patch.object(volume_pair.uuid, 'uuid4', return_value=ATTEMPT), \
             patch.object(volume_pair.time, 'monotonic', side_effect=lambda: now[0]), \
             patch.object(volume_pair.time, 'sleep', side_effect=sleep):
            volume_pair.run_pair(args, {'controlUrl': 'fixture-parameter'},
                {'public_key': 'host-key', 'device_id': 'host-device'},
                {'public_key': 'client-key', 'device_id': 'client-device'}, SOURCE,
                launch=launch, read=read, write=write, passed=passed, attempts=self.attempts)
        return self.launches

    def test_all_three_cases_launch_real_methods_and_flags(self):
        for case, (audio, view_only) in CASES.items():
            with self.subTest(case=case):
                host, client = self.execute(case)
                self.assertEqual(volume_pair.HOST_TEST, host[1])
                self.assertEqual(volume_pair.CLIENT_TEST, client[1])
                for launch in (host, client):
                    self.assertEqual(str(audio).lower(), launch[2]['audio'])
                    self.assertEqual(str(view_only).lower(), launch[2]['viewOnly'])
                    self.assertEqual(case, launch[2]['volumeCase'])
                    self.assertEqual(ATTEMPT, launch[2]['attempt'])
                    self.assertEqual(SOURCE['source_sha'], launch[2]['sourceSha'])
                    self.assertEqual(SOURCE['test_apk_sha256'], launch[2]['testApkSha256'])
                self.assertEqual('client-key', host[2]['mediaPeerKey'])
                self.assertEqual('host-key', client[2]['mediaPeerKey'])
                self.assertEqual('host-device', client[2]['mediaTarget'])
                self.assertEqual([ATTEMPT], self.attempts)
                self.assertLess(self.events.index(('passed', 'client-0-instrumentation.txt')),
                                self.events.index(('write', 'host', 'volume-client-released.json')))

    def test_flags_cannot_silently_select_another_scenario(self):
        for case, (audio, view_only) in CASES.items():
            for flags in ((not audio, view_only), (audio, not view_only)):
                with self.subTest(case=case, flags=flags), self.assertRaises(ValueError):
                    volume_pair.parameters(case, *flags, SOURCE, ATTEMPT)

    def test_failed_missing_or_stale_terminal_evidence_never_finishes_host(self):
        for fault in ('client_nonzero', 'client_failure', 'missing_release', 'failed_release',
                      'not_released', 'wrong_release_attempt', 'wrong_target', 'wrong_request_binding'):
            with self.subTest(fault=fault), self.assertRaises((ValueError, RuntimeError)):
                self.execute(fault=fault)
            self.assertNotIn(('write', 'host', 'volume-client-released.json'), self.events)

    def test_stalled_client_or_stale_ready_times_out_without_pixel_handshake(self):
        for fault in ('client_hangs', 'wrong_ready_attempt'):
            with self.subTest(fault=fault), self.assertRaises(TimeoutError):
                self.execute(fault=fault)
            self.assertNotIn(('write', 'host', 'volume-client-released.json'), self.events)

    def test_host_cannot_succeed_before_client_release_or_hide_failure(self):
        for fault in ('early_host', 'host_failure', 'host_nonzero'):
            with self.subTest(fault=fault), self.assertRaises((ValueError, RuntimeError)):
                self.execute(fault=fault)



if __name__ == '__main__':
    unittest.main()
