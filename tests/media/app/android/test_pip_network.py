# SPDX-License-Identifier: AGPL-3.0-only
"""真实 /proc 格式与命令编排的文件/mock 回归；不启动 ADB。"""
import json
from pathlib import Path
from types import SimpleNamespace
import tempfile
import unittest

from pip_network import PipNetwork, udp_ports

UDP = '''  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode
  1: 00000000:C350 00000000:0000 07 00000000:00000000 00:00000000 00000000 10123 0 12345
  2: 0100007F:C351 00000000:0000 07 00000000:00000000 00:00000000 00000000 10123 0 12346
  3: 00000000:C352 00000000:0000 07 00000000:00000000 00:00000000 00000000 10001 0 12347
'''


class NetworkTests(unittest.TestCase):
    def test_selects_actual_ephemeral_port_and_uid_without_loopback_media_ports(self):
        self.assertEqual({50000}, udp_ports(UDP, 10123))
        self.assertEqual({50002}, udp_ports(UDP, 10001))

    def execute(self, failure=None):
        with tempfile.TemporaryDirectory() as temp:
            args = SimpleNamespace(host='emulator-5554', client='emulator-5556', advertise_ip='10.0.2.2',
                                   host_port=48751, client_port=48752, output=Path(temp))
            calls, roots = [], set()

            def adb(serial, *command, **kwargs):
                calls.append((serial, command))
                text = ''
                if command == ('shell', 'id', '-u'):
                    text = '0\n' if serial in roots else '2000\n'
                elif command == ('root',):
                    if failure == 'root':
                        raise RuntimeError('adbd cannot run as root in production builds')
                    roots.add(serial)
                elif command == ('unroot',):
                    roots.discard(serial)
                elif command[:3] == ('shell', 'run-as', 'app'):
                    text = '10123\n'
                elif command == ('shell', 'cat', '/proc/net/udp'):
                    text = UDP
                elif command[:3] == ('emu', 'redir', 'add'):
                    text = 'KO: port is busy\n' if failure == 'redir' else 'OK\n'
                elif command[:3] == ('emu', 'redir', 'del'):
                    text = 'OK\n'
                elif '-I' in command and failure == 'iptables':
                    raise RuntimeError('iptables denied')
                return SimpleNamespace(stdout=text, stderr='')

            network = PipNetwork(args, adb, 'app')
            try:
                network.prepare()
                network.configure({'bind_ip': '10.0.2.16', 'uid': 10123, 'activity': 'MainActivity'})
                network.tick(); network.tick()
            except Exception:
                self.assertTrue(failure)
            finally:
                self.assertEqual([], network.close())
            self.assertEqual(set(), roots)
            document = json.loads((Path(temp) / 'pip-network.json').read_text())
            return calls, document

    def test_installs_exact_port_dnat_and_restores_only_its_own_changes(self):
        calls, document = self.execute()
        self.assertEqual([{'guest_ip': '10.0.2.16', 'guest_port': 50000, 'runner_port': 48752, 'uid': 10123}], document['mappings'])
        adds = [c for _, c in calls if c[:3] == ('emu', 'redir', 'add')]
        self.assertEqual([('emu', 'redir', 'add', 'udp:48752:50000')], adds)
        rule = next(c for _, c in calls if '-I' in c)
        self.assertIn('10.0.2.16/32', rule)
        self.assertIn('50000', rule)
        self.assertIn('10.0.2.2:48752', rule)
        self.assertIn('--uid-owner', rule)
        self.assertTrue(any('-D' in c for _, c in calls))
        self.assertFalse(any('-F' in c for _, c in calls))

    def test_partial_network_failures_keep_diagnostics_and_cleanup(self):
        for fault in ('root', 'redir', 'iptables'):
            with self.subTest(fault=fault):
                calls, document = self.execute(fault)
                self.assertEqual([], document['mappings'])
                if fault == 'root':
                    self.assertEqual('blocked', document['status'])
                if fault == 'iptables':
                    self.assertTrue(any(c[:3] == ('emu', 'redir', 'del') for _, c in calls))


if __name__ == '__main__':
    unittest.main()
