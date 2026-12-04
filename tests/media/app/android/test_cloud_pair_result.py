# SPDX-License-Identifier: AGPL-3.0-only
"""文件与内存夹具：验证失败优先级和原双轮合同，不启动设备或媒体。"""
from pathlib import Path
import unittest
from unittest.mock import patch

import cloud_pair


class HostResultFixtures(unittest.TestCase):
    def test_failed_host_is_not_masked_by_missing_formal_clients(self):
        with patch.object(Path, 'read_text', return_value=(
                'java.lang.IllegalArgumentException: 正式 UI 节点不可点击：跳过\n'
                'FAILURES!!!\nTests run: 1, Failures: 1\n')):
            with self.assertRaisesRegex(RuntimeError, 'HostDeviceHarness 失败'):
                cloud_pair.validate_host_result(Path('host.txt'), formal=True, client_count=0)

    def test_successful_formal_host_still_requires_exactly_two_clients(self):
        with patch.object(Path, 'read_text', return_value='OK (1 test)\n'):
            for count in (0, 1, 3):
                with self.subTest(count=count), self.assertRaisesRegex(RuntimeError, '恰好两次'):
                    cloud_pair.validate_host_result(Path('host.txt'), formal=True, client_count=count)
            cloud_pair.validate_host_result(Path('host.txt'), formal=True, client_count=2)

    def test_original_host_failure_markers_remain_rejected(self):
        for marker in ('FAILURES!!!', 'INSTRUMENTATION_FAILED', 'Process crashed', 'shortMsg=crash'):
            with self.subTest(marker=marker), patch.object(Path, 'read_text', return_value='OK (1 test)\n' + marker):
                with self.assertRaisesRegex(RuntimeError, 'HostDeviceHarness 失败'):
                    cloud_pair.validate_host_result(Path('host.txt'), formal=False, client_count=1)

    def test_nonformal_success_keeps_its_original_client_count_contract(self):
        with patch.object(Path, 'read_text', return_value='OK (1 test)\n'):
            for count in (0, 1, 2):
                cloud_pair.validate_host_result(Path('host.txt'), formal=False, client_count=count)


if __name__ == '__main__':
    unittest.main()
