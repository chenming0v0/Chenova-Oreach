// SPDX-License-Identifier: AGPL-3.0-only
#include "../../../engine/media-client/native/video_receive_statistics.h"

#include <cassert>
#include <cstdint>
#include <memory>

int main() {
    using om::VideoReceiveStatistics;

    // Out-of-order arrival fills a short hole; a duplicate must not inflate
    // received packets or bytes. The range stays in wire-sequence space.
    auto reordered = std::make_unique<VideoReceiveStatistics>();
    reordered->receive(100, 10, 1'000);
    reordered->receive(102, 30, 1'010);
    reordered->receive(101, 20, 1'020);
    reordered->receive(102, 30, 1'030);
    auto snapshot = reordered->snapshot(1'030);
    assert(snapshot.window_start_us == 0 && snapshot.window_end_us == 1'030);
    assert(snapshot.has_sequence_range);
    assert(snapshot.expected_packets == 3 && snapshot.received_packets == 3);
    assert(snapshot.missing_packets == 0 && snapshot.received_bytes == 60);
    assert(snapshot.out_of_order_packets == 1);

    // A settled continuous gap is counted packet-by-packet and contributes to
    // longest gap; it closes when the next received packet arrives.
    auto burst = std::make_unique<VideoReceiveStatistics>();
    burst->receive(10, 100, 1'000'000);
    burst->receive(14, 140, 1'010'000);
    snapshot = burst->snapshot(1'050'000);
    assert(snapshot.expected_packets == 2 && snapshot.missing_packets == 0);
    snapshot = burst->snapshot(1'200'000);
    assert(snapshot.first_sequence == 10 && snapshot.last_sequence == 14);
    assert(snapshot.expected_packets == 5 && snapshot.received_packets == 2);
    assert(snapshot.missing_packets == 3 && snapshot.current_gap == 0);
    assert(!snapshot.has_current_gap);
    assert(snapshot.longest_gap == 3);
    burst->record_recovered(256, 1'200'000);
    burst->record_completed(1'200'000, 2);
    burst->record_timeout(1'200'000, 3);
    burst->record_frame_timeout(1'200'000, 2);
    burst->record_path(36, true, 4, true, 1'200'000);
    snapshot = burst->snapshot(1'200'000);
    assert(snapshot.recovered_blocks == 1 && snapshot.recovered_bytes == 256);
    assert(snapshot.completed_blocks == 2 && snapshot.failed_blocks == 3);
    assert(snapshot.timed_out_frames == 2);
    assert(snapshot.has_round_trip && snapshot.round_trip_ms == 36);
    assert(snapshot.has_jitter && snapshot.jitter_ms == 4);
    snapshot = burst->snapshot(1'700'001);
    assert(snapshot.recovered_blocks == 0 && snapshot.recovered_bytes == 0);
    assert(snapshot.completed_blocks == 0 && snapshot.failed_blocks == 0);
    assert(snapshot.timed_out_frames == 0);
    assert(!snapshot.has_round_trip && !snapshot.has_jitter);

    // The 500 ms packet window drops old observations rather than carrying
    // their holes into a later window or treating inactivity as packet loss.
    auto rolling = std::make_unique<VideoReceiveStatistics>();
    rolling->receive(200, 5, 2'000'000);
    rolling->receive(201, 7, 2'300'000);
    rolling->receive(202, 9, 2'600'000);
    snapshot = rolling->snapshot(2'700'000);
    assert(snapshot.window_start_us == 2'200'000 && snapshot.window_end_us == 2'700'000);
    assert(snapshot.has_sequence_range);
    assert(snapshot.first_sequence == 201 && snapshot.last_sequence == 202);
    assert(snapshot.expected_packets == 2 && snapshot.received_packets == 2);
    assert(snapshot.missing_packets == 0 && snapshot.received_bytes == 16);
    snapshot = rolling->snapshot(3'100'001);
    assert(!snapshot.has_sequence_range);
    assert(snapshot.expected_packets == 0 && snapshot.received_packets == 0);

    // Serial arithmetic crosses uint16 wrap and allows a late packet still
    // inside the bounded serial window to resolve an unsettled/missing slot.
    auto wrapped = std::make_unique<VideoReceiveStatistics>();
    wrapped->receive(65'534, 11, 4'000'000);
    wrapped->receive(0, 13, 4'010'000);
    wrapped->receive(1, 17, 4'020'000);
    snapshot = wrapped->snapshot(4'150'000);
    assert(snapshot.has_sequence_range);
    assert(snapshot.first_sequence == 65'534 && snapshot.last_sequence == 1);
    assert(snapshot.expected_packets == 4 && snapshot.received_packets == 3);
    assert(snapshot.missing_packets == 1 && snapshot.current_gap == 0);
    assert(snapshot.longest_gap == 1);
    wrapped->receive(65'535, 12, 4'160'000);
    snapshot = wrapped->snapshot(4'160'000);
    assert(snapshot.first_sequence == 65'534 && snapshot.last_sequence == 1);
    assert(snapshot.expected_packets == 4 && snapshot.received_packets == 4);
    assert(snapshot.missing_packets == 0 && snapshot.received_bytes == 53);
    assert(snapshot.out_of_order_packets == 1);

    // A packet older than the stream's initial serial is rejected as late;
    // it must not contaminate the current receive window.
    auto stale = std::make_unique<VideoReceiveStatistics>();
    stale->receive(1, 1, 5'000'000);
    stale->receive(65'535, 99, 5'010'000);
    snapshot = stale->snapshot(5'010'000);
    assert(snapshot.late_packets == 1);
    assert(snapshot.first_sequence == 1 && snapshot.last_sequence == 1);
    assert(snapshot.expected_packets == 1 && snapshot.received_packets == 1);
    assert(snapshot.received_bytes == 1);

    // Packets older than the 4096-serial ring are rejected and counted late.
    auto evicted = std::make_unique<VideoReceiveStatistics>();
    evicted->receive(0, 1, 5'100'000);
    evicted->receive(5'000, 2, 5'110'000);
    evicted->receive(0, 99, 5'120'000);
    snapshot = evicted->snapshot(5'120'000);
    assert(snapshot.late_packets == 1);
    assert(snapshot.has_sequence_range && snapshot.first_sequence == 5'000);
    assert(snapshot.last_sequence == 5'000);
    assert(snapshot.expected_packets == 1 && snapshot.received_packets == 1);
    assert(snapshot.received_bytes == 2);

    // Generation reset clears sequence history, window events, and path samples.
    wrapped->reset();
    snapshot = wrapped->snapshot(4'200'000);
    assert(!snapshot.has_sequence_range);
    assert(snapshot.expected_packets == 0 && snapshot.received_packets == 0);
    assert(snapshot.out_of_order_packets == 0 && snapshot.late_packets == 0);
    wrapped->receive(9, 4, 4'210'000);
    snapshot = wrapped->snapshot(4'210'000);
    assert(snapshot.has_sequence_range);
    assert(snapshot.first_sequence == 9 && snapshot.last_sequence == 9);
    assert(snapshot.received_packets == 1 && snapshot.received_bytes == 4);
    auto reset_report = wrapped->take_report(4'310'000);
    assert(reset_report.valid && reset_report.report_sequence == 1);
    assert(reset_report.has_sequence_range);
    assert(reset_report.first_sequence == 9 && reset_report.last_sequence == 9);
    assert(reset_report.expected_packets == 1 && reset_report.received_packets == 1);
    assert(reset_report.received_bytes == 4);

    // take_report() emits disjoint settled intervals with monotonic report ids,
    // unlike snapshot(), which is a non-consuming rolling diagnostic view.
    auto reports = std::make_unique<VideoReceiveStatistics>();
    reports->receive(300, 10, 6'000'000);
    reports->receive(301, 20, 6'100'000); // exactly the first report's closed end
    reports->record_frame_timeout(6'100'000); // boundary event belongs to the right-closed first report
    auto report = reports->take_report(6'200'000);
    assert(report.valid && !report.coverage_truncated);
    assert(report.report_sequence == 1 && report.window_end_us == 6'100'000);
    assert(report.has_sequence_range);
    assert(report.first_sequence == 300 && report.last_sequence == 301);
    assert(report.expected_packets == 2 && report.received_packets == 2);
    assert(report.received_bytes == 30 && report.timed_out_frames == 1);
    report = reports->take_report(6'200'000);
    assert(!report.valid && report.report_sequence == 2);
    assert(!report.has_sequence_range && report.expected_packets == 0);
    report = reports->take_report(6'300'000);
    assert(report.valid && report.report_sequence == 3);
    assert(!report.has_sequence_range && report.expected_packets == 0);
    assert(report.timed_out_frames == 0);
    reports->receive(302, 30, 6'250'000);
    report = reports->take_report(6'400'000);
    assert(report.valid && report.report_sequence == 4);
    assert(report.has_sequence_range);
    assert(report.first_sequence == 302 && report.last_sequence == 302);
    assert(report.expected_packets == 1 && report.received_packets == 1);
    assert(report.received_bytes == 30);

    // A sequence hole spanning report boundaries across uint16 wrap is charged
    // exactly once, when a later packet closes the observable interval.
    auto wrapped_reports = std::make_unique<VideoReceiveStatistics>();
    wrapped_reports->receive(65'534, 10, 10'000'000);
    report = wrapped_reports->take_report(10'200'000);
    assert(report.valid && report.has_sequence_range);
    assert(report.report_sequence == 1);
    assert(report.first_sequence == 65'534 && report.last_sequence == 65'534);
    assert(report.expected_packets == 1 && report.received_packets == 1);
    assert(report.missing_packets == 0 && report.received_bytes == 10);

    wrapped_reports->receive(0, 30, 10'200'000); // 65'535 was lost across the boundary
    wrapped_reports->receive(1, 40, 10'300'000);
    report = wrapped_reports->take_report(10'500'000);
    assert(report.valid && report.has_sequence_range);
    assert(report.report_sequence == 2);
    assert(report.first_sequence == 65'535 && report.last_sequence == 1);
    assert(report.expected_packets == 3 && report.received_packets == 2);
    assert(report.missing_packets == 1 && report.received_bytes == 70);
    report = wrapped_reports->take_report(10'700'000);
    assert(report.valid && report.report_sequence == 3);
    assert(!report.has_sequence_range);
    assert(report.expected_packets == 0 && report.received_packets == 0);
    assert(report.missing_packets == 0 && report.received_bytes == 0);

    // A long polling outage invalidates and advances the observed watermark;
    // the next report must contain only packets received after that boundary.
    auto idle = std::make_unique<VideoReceiveStatistics>();
    idle->receive(400, 40, 8'000'000);
    report = idle->take_report(8'200'000);
    assert(report.valid && report.has_sequence_range);
    assert(report.first_sequence == 400 && report.last_sequence == 400);
    report = idle->take_report(8'800'000);
    assert(!report.valid && report.coverage_truncated);
    assert(!report.has_sequence_range);
    idle->receive(401, 41, 8'850'000);
    report = idle->take_report(9'050'000);
    assert(report.valid && !report.coverage_truncated);
    assert(report.has_sequence_range);
    assert(report.first_sequence == 401 && report.last_sequence == 401);
    assert(report.expected_packets == 1 && report.received_packets == 1);
    assert(report.received_bytes == 41);

    // A report whose 4096-slot packet ring overwrote data inside the interval
    // must be explicitly invalid rather than silently undercounting coverage.
    auto saturated = std::make_unique<VideoReceiveStatistics>();
    for (unsigned n = 0; n < 5'000; ++n) {
        saturated->receive(static_cast<std::uint16_t>(n), 1, 7'000'000 + n * 50);
    }
    report = saturated->take_report(7'400'000);
    assert(!report.valid && report.coverage_truncated);
}
