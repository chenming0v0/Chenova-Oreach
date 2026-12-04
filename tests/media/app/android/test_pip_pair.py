# SPDX-License-Identifier: AGPL-3.0-only
"""内存进程/观测文件时序；不执行设备命令。"""
from copy import deepcopy
from pathlib import Path
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import pip_pair
from pip_evidence import CASES, binding

SOURCE = {'source_sha': 'a' * 40, 'run_id': '328', 'run_attempt': '1',
          'app_apk_sha256': 'b' * 64, 'test_apk_sha256': 'c' * 64}
ATTEMPT = '00000000-0000-4000-8000-000000000328'


class Process:
    returncode = None

    def poll(self):
        return self.returncode


class PairTests(unittest.TestCase):
    def execute(self, case='realSystemPipControl', fault=None):
        args = SimpleNamespace(case=case, host='host', client='client', host_port=48751, output=Path('memory-only'))
        header = dict(attempt=ATTEMPT, case=CASES[case], binding=binding(SOURCE), sdk=34)
        request = dict(deepcopy(header), status='running', device_id='host-device')
        ready = dict(deepcopy(header), status='ready')
        probe = dict(deepcopy(header), status='network-ready', uid=10123, bind_ip='10.0.2.16', activity='MainActivity')
        release = dict(deepcopy(header), status='passed', release={key: True for key in
                       ('closed', 'surface_removed', 'rust_authorization_revoked', 'old_action_rejected')})
        if fault == 'stale_request':
            request['attempt'] = 'stale'
        if fault == 'wrong_target':
            request['device_id'] = 'other'
        if fault == 'wrong_binding':
            probe['binding']['source_sha'] = 'd' * 40
        if fault == 'stale_ready':
            ready['attempt'] = 'stale'
        if fault == 'wrong_release':
            release['release']['surface_removed'] = False
        if fault == 'stale_release':
            release['attempt'] = 'stale'
        self.events, self.launches = [], []
        host, client = Process(), Process()
        clock = [0]
        attempts = []

        def launch(serial, method, params, label, path):
            self.launches.append((serial, method, params))
            if serial == 'host' and fault == 'early_host':
                host.returncode = 0
            return host if serial == 'host' else client

        def read(serial, name):
            if name == 'request-ready.json':
                return request
            if name == 'pip-network-client.json':
                return probe
            if name == 'pip-host-ready.json':
                return ready
            if name == 'fixture.json':
                return {'attempt': ATTEMPT, 'nonce': ATTEMPT}
            if name.startswith('formal-probe-'):
                return {'attempt': ATTEMPT, 'id': name}
            if name == 'pip-client-released.json':
                self.assertEqual(0, client.returncode)
                return None if fault == 'missing_release' else release
            self.fail(name)

        def write(serial, name, value):
            self.events.append(('write', name))
            if name == 'pip-client-released.json':
                self.assertEqual(0, client.returncode)
                host.returncode = 0
            if name == 'pip-host-ready.json' and fault != 'hang':
                client.returncode = 7 if fault == 'nonzero' else 0

        def configure(value):
            self.events.append(('network', value['bind_ip']))
            if fault == 'unreachable':
                raise ValueError('AVD lacks root route capability')

        def passed(path):
            self.events.append(('passed', path.name))
            return not (path.name.startswith('client') and fault == 'junit_failure')

        def sleep(_):
            clock[0] += 61

        network = SimpleNamespace(configure=configure, tick=lambda: self.events.append(('tick',)))
        with patch.object(pip_pair.uuid, 'uuid4', return_value=ATTEMPT), \
             patch.object(pip_pair.time, 'monotonic', side_effect=lambda: clock[0]), \
             patch.object(pip_pair.time, 'sleep', side_effect=sleep):
            pip_pair.run_pair(args, {}, {'public_key': 'host-key', 'device_id': 'host-device'},
                {'public_key': 'client-key'}, SOURCE, launch=launch, read=read, write=write,
                passed=passed, attempts=attempts, network=network)
        self.assertEqual([ATTEMPT], attempts)

    def test_control_and_watch_use_real_activity_test_and_network_gate(self):
        for case in CASES:
            with self.subTest(case=case):
                self.execute(case)
                host, client = self.launches
                self.assertEqual(pip_pair.HOST_TEST, host[1])
                self.assertEqual(pip_pair.CLIENT_TEST, client[1])
                self.assertEqual(CASES[case], client[2]['pipCase'])
                self.assertNotIn('bindAddress', client[2])
                self.assertNotIn('viewOnly', host[2])
                self.assertEqual('host-device', client[2]['mediaTarget'])
                self.assertLess(self.events.index(('network', '10.0.2.16')),
                                self.events.index(('write', 'pip-network-ready.json')))
                self.assertLess(self.events.index(('passed', 'client-0-instrumentation.txt')),
                                self.events.index(('write', 'pip-client-released.json')))

    def test_failed_process_stale_release_or_unreachable_network_cannot_pass(self):
        for fault in ('wrong_target', 'wrong_binding', 'wrong_release', 'stale_release', 'missing_release',
                      'nonzero', 'junit_failure', 'early_host', 'unreachable'):
            with self.subTest(fault=fault), self.assertRaises(ValueError):
                self.execute(fault=fault)
            self.assertNotIn(('write', 'pip-client-released.json'), self.events)

    def test_stale_readiness_and_hung_client_time_out(self):
        for fault in ('stale_request', 'stale_ready', 'hang'):
            with self.subTest(fault=fault), self.assertRaises(TimeoutError):
                self.execute(fault=fault)
            self.assertNotIn(('write', 'pip-client-released.json'), self.events)

    def test_pip_classes_and_both_rounds_are_wired(self):
        import cloud_pair
        self.assertTrue(set(CASES).issubset(cloud_pair.HOST_CASES))
        root = Path(__file__).resolve().parents[4]
        standalone = (root / 'tests/media/android-client/cloud_instrumentation.sh').read_text(encoding='utf-8')
        from instrumentation_contract import source_contract
        self.assertIn('instrumentation_contract.py classes', standalone)
        for name in ('AndroidPipOwnerTest', 'AndroidPipAvailabilityTest'):
            self.assertIn('io.github.chenming0v0.oreach.android.media.' + name, source_contract()['classes'])
        workflow = (root / '.github/workflows/media-control2.yml').read_text(encoding='utf-8')
        self.assertIn('cancel-in-progress: false', workflow)
        self.assertIn('run_case realSystemPipControl true --enable-host-accessibility', workflow)
        self.assertIn('run_case realSystemPipWatch true --view-only --enable-host-accessibility', workflow)
        self.assertIn('validate_pip_run(case_root, status', workflow)


if __name__ == '__main__':
    unittest.main()
