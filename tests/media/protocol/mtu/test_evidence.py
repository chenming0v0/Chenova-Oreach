# SPDX-License-Identifier: AGPL-3.0-only
"""纯文件/内存拒收回归；fixture不计为真实抓包或native运行。"""
import copy
import json
from pathlib import Path
import tempfile
import unittest
from capture_rules import bind_source, check_rows, endpoint, load_mapping, payload_bound
from native_evidence import MODES, verify_native
from source_patch import digest
from test_source_evidence import SourceTests

IDENTITY = {'source_sha': 'a' * 40, 'run_id': '438', 'run_attempt': '1'}


def flow(channel, direction, layer='upstream_udp', index=0):
    return {'src': {'address': '127.0.0.1', 'port': 30000 + index},
            'dst': {'address': '127.0.0.2', 'port': 40000 + index},
            'channel': channel, 'direction': direction, 'layer': layer,
            'wire_media_id': 438, 'revision': 1}


def audio(length, fec):
    return bytes([0x80, 127 if fec else 97]) + bytes(length - 2)


def row(f, body):
    return '\t'.join(['2000', '2000', f['src']['address'], '', f['dst']['address'], '',
                      str(f['src']['port']), str(f['dst']['port']), str(len(body) + 8), body.hex()])


def capture_fixture():
    flows, rows = {}, []
    for index, (channel, direction, body) in enumerate([
        ('video', 'host_to_client', bytes(1040)), ('video', 'client_to_host', b'PING'),
        ('audio', 'host_to_client', audio(1308, False)), ('audio', 'host_to_client', audio(1320, True)),
        ('audio', 'client_to_host', bytes(20)), ('control', 'host_to_client', bytes(900)),
        ('control', 'client_to_host', bytes(900)),
    ]):
        f = flow(channel, direction, index=index)
        flows[endpoint(f['src']) + endpoint(f['dst'])] = f
        rows.append(row(f, body))
    return flows, rows


class CaptureTests(unittest.TestCase):
    def test_exact_bounds_and_both_directions(self):
        flows, rows = capture_fixture()
        self.assertEqual(len(check_rows('\n'.join(rows), flows, True)), 7)
        for index, size in [(0, 1041), (2, 1309), (3, 1321), (5, 901), (6, 901)]:
            bad = rows.copy()
            f = list(flows.values())[index]
            body = audio(size, index == 3) if index in (2, 3) else bytes(size)
            bad[index] = row(f, body)
            with self.subTest(index=index), self.assertRaises(ValueError):
                check_rows('\n'.join(bad), flows)
        for channel in ['video', 'audio']:
            with self.assertRaises(ValueError):
                payload_bound(flow(channel, 'client_to_host'), bytes(21))

    def test_envelope_layers_are_stripped_once_and_validated(self):
        for version, header in [(1, 10), (2, 18)]:
            f = flow('audio', 'host_to_client', f'oreach_v{version}')
            envelope = bytes([version, 5]) + (438).to_bytes(8, 'big')
            if version == 2:
                envelope += (1).to_bytes(8, 'big')
            name, length, maximum = payload_bound(f, envelope + audio(1320, True))
            self.assertEqual((length, maximum, len(envelope)), (1320, 1320, header))
            for bad in [bytes([3]) + envelope[1:], bytes([version, 3]) + envelope[2:],
                        envelope[:2] + (439).to_bytes(8, 'big') + envelope[10:], envelope[:9]]:
                with self.assertRaises(ValueError):
                    payload_bound(f, bad + audio(1320, True))
            with self.assertRaises(ValueError):
                payload_bound(f, audio(1320, True))
        f = flow(None, 'host_to_client', 'outer_quic')
        self.assertEqual(payload_bound(f, bytes(1452)), ('outer_quic_host_to_client', 1452, 1452))

    def test_missing_mapping_channel_or_truncated_capture_is_rejected(self):
        flows, rows = capture_fixture()
        cases = ['\n'.join(rows[:-1]), '\n'.join(rows).replace('2000\t2000', '1900\t2000', 1),
                 '\n'.join(rows).replace('30000\t40000', '30099\t40000', 1),
                 '\n'.join(rows).replace('\t1048\t', '\t1047\t', 1)]
        for text in cases:
            with self.assertRaises(ValueError):
                check_rows(text, flows)
        with self.assertRaises(ValueError):
            check_rows('\n'.join(rows), {})

    def test_endpoint_log_and_source_identity_are_required(self):
        source = {'passed': True, 'kind': 'verified-production-packet-source',
                  'reference_sha256': 'r', **IDENTITY}
        bind_source(source, IDENTITY, 'r')
        for key, value in [('passed', False), ('source_sha', 'b' * 40), ('run_id', '439'),
                           ('run_attempt', '2'), ('reference_sha256', 'old')]:
            with self.assertRaises(ValueError):
                bind_source({**source, key: value}, IDENTITY, 'r')
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            f = flow('audio', 'host_to_client')
            trace = json.dumps({'kind': 'observed-media-endpoint', **IDENTITY, 'flow': f}).encode()
            (root / 'endpoints.jsonl').write_bytes(trace)
            mapping = {'schema': 1, 'kind': 'observed-media-endpoint-map', **IDENTITY,
                       'pcap_sha256': 'pcap', 'endpoint_log': {'path': 'endpoints.jsonl', 'sha256': digest(trace)},
                       'flows': [{'line': 1, 'flow': f}]}
            p = root / 'map.json'
            p.write_text(json.dumps(mapping))
            self.assertEqual(len(load_mapping(p, IDENTITY, 'pcap')), 1)
            bad = copy.deepcopy(mapping)
            bad['flows'][0]['flow']['direction'] = 'client_to_host'
            p.write_text(json.dumps(bad))
            with self.assertRaises(ValueError):
                load_mapping(p, IDENTITY, 'pcap')
            p.write_text(json.dumps(mapping))
            (root / 'endpoints.jsonl').write_bytes(trace + b' ')
            with self.assertRaises(ValueError):
                load_mapping(p, IDENTITY, 'pcap')
            (root / 'endpoints.jsonl').unlink()
            with self.assertRaises(FileNotFoundError):
                load_mapping(p, IDENTITY, 'pcap')


class NativeEvidenceTests(unittest.TestCase):
    def test_exact_native_modes_and_reject_incomplete_evidence(self):
        # 只用于校验器拒收回归，不能作为原生执行输出交付。
        rows = []
        for channels, rate, duration in sorted(MODES):
            bound = (rate * duration + 4000) // 8000
            rows.append({'kind': 'real-opus-cbc-length', 'channels': channels, 'bitrate': rate,
                         'duration_ms': duration, 'opus_bound': bound,
                         'fec_udp_max': (bound // 16 + 1) * 16 + 24})
        rows += [{'kind': 'real-enet-udp', 'negotiated_mtu': n,
                  'client_received_max': n, 'server_received_max': n} for n in [576, 900, 1400]]
        text = ''.join('1: ' + json.dumps(v, separators=(',', ':')) + '\n' for v in rows)
        text += ('1/2 Test #1: upstream_audio_mtu ...... Passed 0.1 sec\n'
                 '2/2 Test #2: upstream_enet_mtu ...... Passed 0.1 sec\n'
                 '100% tests passed, 0 tests failed out of 2\n')
        self.assertEqual(verify_native(text)['ctest_passed'], 2)
        for bad in [text.split('\n', 1)[1], text + text.split('\n')[0] + '\n',
                    text.replace('Passed', 'Skipped', 1), text.replace('"fec_udp_max":1320', '"fec_udp_max":1321'),
                    text.replace('"server_received_max":900', '"server_received_max":899')]:
            with self.assertRaises(ValueError):
                verify_native(bad)


if __name__ == '__main__':
    unittest.main(verbosity=2)
