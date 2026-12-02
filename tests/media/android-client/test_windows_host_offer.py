# SPDX-License-Identifier: AGPL-3.0-only
"""纯 Python 校验 windows_host_offer 的合同检查；不启动 host、不读取网络。"""
import copy
import unittest

import windows_host_offer as contract

FINGERPRINT = 'ab' * 32


def prepared(fingerprint=FINGERPRINT, base=48989):
    offer = {
        'schema_version': 1, 'media_id': 2, 'session_id': 'local-os-harness', 'generation': 1,
        'role': 'host', 'protocol': 'gamestream', 'base_port': base,
        'server_certificate_sha256': fingerprint,
        'app': {'app_id': None, 'app_name': 'Desktop'},
        'display': {'display_id': '\\\\.\\DISPLAY1', 'name': 'GPU · display', 'x': 0, 'y': 0,
                    'width': 1920, 'height': 1080, 'rotation_degrees': 0, 'scale_milli': 1000,
                    'virtual_display': False, 'input_mappable': True},
        'codecs': [{'codec': 'h264', 'max_width': 1280, 'max_height': 720, 'max_fps': 60,
                    'bit_depths': [8], 'hdr': False, 'hardware': True,
                    'implementation': 'h264_nvenc'}],
        'input': {'relative_mouse': True, 'absolute_mouse': True, 'mouse_buttons': True, 'scroll': True,
                  'raw_keyboard': True, 'text': True, 'touch': False, 'tap': False, 'drag': True,
                  'global_back': False, 'global_home': False, 'requires_accessibility': False},
        'audio': {'playback': False, 'system_capture': True, 'modes': ['muted'], 'sample_rates': []},
    }
    ports = {'http': base, 'https': base - 5, 'rtsp': base + 21, 'video': base + 9,
             'control': base + 10, 'audio': base + 11}
    return {'schema_version': 1,
            'context': {'media_id': 1, 'wire_media_id': 2, 'session_id': 'local-os-harness', 'generation': 1},
            'endpoint': {'schema_version': 1, 'address': '127.0.0.1', 'base_port': base, 'ports': ports},
            'offer': offer}


def lifecycle(value=None):
    return {'status': 'passed', 'cases': [{'name': 'unicode_ready', 'status': 'passed',
                                           'prepared': prepared() if value is None else value}]}


class ContractTest(unittest.TestCase):
    def test_accepts_real_windows_host_contract(self):
        document = contract.collect(lifecycle(), {'prepared': prepared()})
        self.assertEqual(document['kind'], contract.KIND)
        self.assertEqual(document['checks']['codec'], 'h264-8bit-720p30')
        self.assertEqual(document['offer']['display']['width'], 1920)
        self.assertTrue(document['checks']['cross_checked_with_protocol_os'])

    def test_accepts_muted_only_audio_and_missing_protocol_evidence(self):
        document = contract.collect(lifecycle())
        self.assertEqual(document['offer']['audio']['modes'], ['muted'])
        self.assertFalse(document['checks']['cross_checked_with_protocol_os'])

    def test_rejects_port_base_mismatch(self):
        value = prepared()
        value['offer']['base_port'] += 1
        with self.assertRaises(contract.ContractError):
            contract.collect(lifecycle(value))

    def test_rejects_wrong_channel_offset(self):
        value = prepared()
        value['endpoint']['ports']['audio'] += 1
        with self.assertRaises(contract.ContractError):
            contract.collect(lifecycle(value))

    def test_rejects_closed_keyboard(self):
        value = prepared()
        value['offer']['input']['raw_keyboard'] = False
        with self.assertRaises(contract.ContractError):
            contract.collect(lifecycle(value))

    def test_rejects_touch_claim(self):
        value = prepared()
        value['offer']['input']['touch'] = True
        with self.assertRaises(contract.ContractError):
            contract.collect(lifecycle(value))

    def test_rejects_uppercase_fingerprint(self):
        value = prepared()
        value['offer']['server_certificate_sha256'] = 'AB' * 32
        with self.assertRaises(contract.ContractError):
            contract.collect(lifecycle(value))

    def test_rejects_small_codec_envelope(self):
        value = prepared()
        value['offer']['codecs'][0]['max_height'] = 480
        with self.assertRaises(contract.ContractError):
            contract.collect(lifecycle(value))

    def test_rejects_hdr_on_eight_bit_h264(self):
        value = prepared()
        value['offer']['codecs'][0]['hdr'] = True
        with self.assertRaises(contract.ContractError):
            contract.collect(lifecycle(value))

    def test_rejects_failed_lifecycle(self):
        value = lifecycle()
        value['status'] = 'failed'
        with self.assertRaises(contract.ContractError):
            contract.collect(value)

    def test_rejects_missing_prepared_case(self):
        with self.assertRaises(contract.ContractError):
            contract.collect({'status': 'passed', 'cases': []})

    def test_rejects_cross_evidence_divergence(self):
        other = prepared()
        other['offer']['input'] = copy.deepcopy(other['offer']['input'])
        other['offer']['input']['text'] = False
        with self.assertRaises(contract.ContractError):
            contract.collect(lifecycle(), {'prepared': other})

    def test_allows_distinct_certificates_across_prepares(self):
        other = prepared(fingerprint='cd' * 32)
        document = contract.collect(lifecycle(), {'prepared': other})
        self.assertEqual(document['offer']['server_certificate_sha256'], FINGERPRINT)


if __name__ == '__main__':
    unittest.main()
