# SPDX-License-Identifier: AGPL-3.0-only
"""保留424全部方法并登记438生产包预算；共用原严格日志和来源校验。"""
from cloud_evidence import (
    GO, ORNOVA_SHA, PYTHON, RUST, archive, check_lock, checksums, dump,
    output, file_size, sources, test_summary,
)
from cloud_evidence import STREAM_TESTS as BASE_TESTS

STREAM_TESTS = {group: set(names) for group, names in BASE_TESTS.items()}
STREAM_TESTS['budget'].update({
    'production_fixed_packet_v1_budget',
    'production_fixed_packet_v2_budget',
})
STREAM_TESTS['quic'].add(
    'stream_packet_bounds::quic_production_bounds_and_runtime_capacity_bidirectional')
