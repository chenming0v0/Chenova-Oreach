# SPDX-License-Identifier: AGPL-3.0-only
"""六通道与生产包预算场景。"""
from cloud_evidence import RUST, STREAM_TESTS as BASE_TESTS, check_lock, test_summary

STREAM_TESTS = {group: set(names) for group, names in BASE_TESTS.items()}
STREAM_TESTS['budget'].update({
    'production_fixed_packet_v1_budget',
    'production_fixed_packet_v2_budget',
})
STREAM_TESTS['quic'].add(
    'stream_packet_bounds::quic_production_bounds_and_runtime_capacity_bidirectional')
