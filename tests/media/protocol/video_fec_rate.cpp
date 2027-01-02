// SPDX-License-Identifier: AGPL-3.0-only
#include "../../../engine/host/video_fec_rate.h"

#include <cassert>
#include <chrono>
#include <cstdint>

using Controller = oreach::VideoFecRate;
using Clock = Controller::Clock;
using namespace std::chrono_literals;

static Controller::Sample sample(Clock::time_point observed_at,
                                 std::int64_t sent_bps,
                                 std::int64_t received_bps,
                                 unsigned loss_basis_points = 1050,
                                 unsigned unrecovered_basis_points = 100,
                                 std::int64_t rtt_ms = 36,
                                 std::int64_t queue_delay_ms = 0,
                                 bool has_video = true,
                                 bool valid_feedback = true,
                                 std::int64_t base_fec_bps = 2'000'000,
                                 std::int64_t video_sent_bps = 10'000'000,
                                 unsigned longest_gap_packets = 0,
                                 unsigned timed_out_frames = 0) {
    Controller::Sample out;
    out.observed_at = observed_at;
    out.sent_bps = sent_bps;
    out.video_sent_bps = video_sent_bps;
    out.received_bps = received_bps;
    out.base_fec_bps = base_fec_bps;
    out.rtt_ms = rtt_ms;
    out.queue_delay_ms = queue_delay_ms;
    out.loss_basis_points = loss_basis_points;
    out.unrecovered_basis_points = unrecovered_basis_points;
    out.longest_gap_packets = longest_gap_packets;
    out.timed_out_frames = timed_out_frames;
    out.has_video = has_video;
    out.valid_feedback = valid_feedback;
    return out;
}

// These are controller regressions, not an RS decoder or a network model.
// Every rate below is a same-window measurement supplied to the real policy.
static void recovery_demand_reaches_useful_protection() {
    const Clock::time_point start{};
    Controller controller(10'000'000, start);
    auto decision = controller.update(sample(start, 12'000'000, 10'740'000,
        1050, 1000), start);
    for (int i = 1; i <= 10; ++i) {
        const auto now = start + i * 100ms;
        const auto sent = 12'000'000 + decision.fec_send_rate_bps;
        decision = controller.update(sample(now, sent, sent * 895 / 1000,
            1050, 1000), now);
        assert(!decision.congested);
        assert(decision.video_target_bps == 10'000'000);
    }
    // K=20 at 10.5% random loss needs R=9 for the ordinary 0.001
    // block-failure target: 45% total parity, 25% above the 20% base.
    // One-percent steps previously left recovery underprotected for seconds.
    assert(decision.fec_send_rate_bps >= 2'500'000);
    const auto protected_rate = decision.fec_send_rate_bps;

    // Recovery success is not permission to throw away useful parity on the
    // next report. Hold it while the stable observation period accumulates.
    for (int i = 1; i <= 20; ++i) {
        const auto now = start + 1s + i * 100ms;
        const auto sent = 12'000'000 + decision.fec_send_rate_bps;
        decision = controller.update(sample(now, sent, sent * 895 / 1000,
            1050, 0, 36, 0, true, true, 2'000'000, 10'000'000, 0, 0), now);
        assert(!decision.congested);
        assert(decision.video_target_bps == 10'000'000);
        assert(decision.fec_send_rate_bps >= protected_rate);
    }
}

static void queue_congestion_does_not_require_recovery_failure() {
    const Clock::time_point start{};
    Controller controller(10'000'000, start);
    auto decision = controller.update(sample(start, 12'000'000, 10'740'000), start);
    for (int i = 1; i <= 5; ++i) {
        const auto now = start + i * 100ms;
        const auto sent = 12'000'000 + decision.fec_send_rate_bps;
        decision = controller.update(sample(now, sent, sent * 895 / 1000), now);
    }
    const auto probed_fec = decision.fec_send_rate_bps;
    assert(probed_fec > 0);
    for (int i = 0; i <= 15; ++i) {
        const auto now = start + 600ms + i * 100ms;
        // FEC can still recover every frame while a saturated path queues.
        // A constant high queue/RTT must remain congestion after delta=0.
        decision = controller.update(sample(now, 15'000'000, 8'000'000,
            1050, 0, 110, 70), now);
        assert(decision.congested && !decision.probing);
        assert(decision.fec_send_rate_bps <= probed_fec);
    }
    assert(decision.video_target_bps < 10'000'000);
    assert(decision.fec_send_rate_bps == 0);
}

static void frame_timeout_is_recovery_demand() {
    const Clock::time_point start{};
    Controller controller(10'000'000, start);
    auto decision = controller.update(sample(start, 12'000'000, 10'740'000,
        1050, 0, 36, 0, true, true, 2'000'000, 10'000'000, 8, 1), start);
    for (int i = 1; i <= 3; ++i) {
        const auto now = start + i * 100ms;
        const auto sent = 12'000'000 + decision.fec_send_rate_bps;
        decision = controller.update(sample(now, sent, sent * 895 / 1000,
            1050, 0, 36, 0, true, true, 2'000'000, 10'000'000, 8, 1), now);
        assert(!decision.congested);
        assert(decision.video_target_bps == 10'000'000);
    }
    assert(decision.fec_send_rate_bps > 0);
}

static void base_parity_change_cannot_confirm_pending_extra() {
    const Clock::time_point start{};
    Controller controller(10'000'000, start);
    auto decision = controller.update(sample(start, 12'000'000, 10'740'000,
        1050, 1000, 36, 0, true, true, 2'000'000, 10'000'000), start);
    decision = controller.update(sample(start + 100ms, 12'000'000, 10'740'000,
        1050, 1000, 36, 0, true, true, 2'000'000, 10'000'000), start + 100ms);
    assert(decision.fec_send_rate_bps > 0);
    const auto pending = decision.fec_send_rate_bps;

    // Total send/receive rises only because mandatory base parity rises. No
    // optional parity was sent, so this cannot promote the pending allowance.
    decision = controller.update(sample(start + 200ms, 12'250'000, 10'963'750,
        1050, 1000, 36, 0, true, true, 2'250'000, 10'000'000), start + 200ms);
    assert(decision.fec_send_rate_bps == pending);
    decision = controller.update(sample(start + 300ms, 12'250'000, 10'963'750,
        1050, 1000, 36, 0, true, true, 2'250'000, 10'000'000), start + 300ms);
    assert(decision.fec_send_rate_bps == pending);
}

static void observed_gap_alone_can_decay_after_recovery() {
    const Clock::time_point start{};
    Controller controller(10'000'000, start);
    auto decision = controller.update(sample(start, 12'000'000, 10'740'000), start);
    for (int i = 1; i <= 10; ++i) {
        const auto now = start + i * 100ms;
        const auto sent = 12'000'000 + decision.fec_send_rate_bps;
        decision = controller.update(sample(now, sent, sent * 895 / 1000), now);
    }
    assert(decision.fec_send_rate_bps > 0);
    const auto held_rate = decision.fec_send_rate_bps;
    for (int i = 1; i <= 31; ++i) {
        const auto now = start + 1s + i * 100ms;
        const auto sent = 12'000'000 + decision.fec_send_rate_bps;
        decision = controller.update(sample(now, sent, sent * 895 / 1000,
            1050, 0, 36, 0, true, true, 2'000'000, 10'000'000, 1, 0), now);
    }
    assert(decision.fec_send_rate_bps < held_rate);
}

int main() {
    recovery_demand_reaches_useful_protection();
    queue_congestion_does_not_require_recovery_failure();
    frame_timeout_is_recovery_demand();
    base_parity_change_cannot_confirm_pending_extra();
    observed_gap_alone_can_decay_after_recovery();
    const Clock::time_point start{};
    Controller controller(10'000'000, start);

    // 10 Mbps is the pure video target. Stable 10.5% loss with recovery
    // demand and delivered bytes tracking sent bytes should add FEC only.
    auto decision = controller.update(sample(start, 12'000'000, 10'740'000), start);
    assert(decision.valid_feedback);
    assert(decision.video_target_bps == 10'000'000);
    assert(decision.fec_send_rate_bps == 0);
    for (int i = 1; i <= 5; ++i) {
        const auto now = start + i * 100ms;
        const auto previous_fec = decision.fec_send_rate_bps;
        const auto sent = 12'000'000 + previous_fec;
        decision = controller.update(sample(now, sent, sent * 895 / 1000), now);
        assert(decision.valid_feedback && !decision.congested);
        assert(decision.video_target_bps == 10'000'000);
        assert(decision.fec_send_rate_bps > 0);
        assert(decision.fec_send_rate_bps > previous_fec);
    }
    const auto probed_fec = decision.fec_send_rate_bps;

    // Duplicate and out-of-order reports remain fresh but contain no new
    // measurement. They must not spend the same observation on another probe.
    const auto last_sent = 12'000'000 + probed_fec;
    decision = controller.update(sample(start + 500ms, last_sent, last_sent * 895 / 1000), start + 550ms);
    assert(decision.fec_send_rate_bps == probed_fec);
    assert(decision.video_target_bps == 10'000'000);
    decision = controller.update(sample(start + 400ms, last_sent, last_sent * 895 / 1000), start + 600ms);
    assert(decision.fec_send_rate_bps == probed_fec);
    assert(decision.video_target_bps == 10'000'000);

    // One sudden queue/capacity event immediately stops additive probing and
    // backs off FEC, but a single burst is not enough to lower video target.
    auto now = start + 700ms;
    decision = controller.update(sample(now, 12'000'000, 8'000'000, 1050, 100, 80, 60), now);
    assert(decision.congested && !decision.probing);
    assert(decision.fec_send_rate_bps < probed_fec);
    assert(decision.video_target_bps == 10'000'000);

    // Persistent delivery shortfall plus rising queue is congestion: the
    // probe stays stopped and the encoding goal retreats gradually.
    for (int i = 1; i <= 4; ++i) {
        now = start + 700ms + i * 350ms;
        decision = controller.update(sample(now, 12'000'000, 8'000'000, 1050, 100, 90, 65), now);
        assert(decision.congested && !decision.probing);
    }
    assert(decision.congested);
    assert(decision.fec_send_rate_bps < probed_fec);
    assert(decision.video_target_bps < 10'000'000);
    assert(decision.video_target_bps >= 100'000);
    const auto reduced_video = decision.video_target_bps;

    // Once delivery and path delay recover, the video goal rises smoothly,
    // never above the latest user target; loss by itself is not congestion.
    for (int i = 1; i <= 36; ++i) {
        now = start + 2'200ms + i * 100ms;
        const auto sent = decision.video_target_bps + 2'000'000 + decision.fec_send_rate_bps;
        decision = controller.update(sample(now, sent, sent * 895 / 1000, 1050, 0, 36, 0,
            true, true, 2'000'000, decision.video_target_bps), now);
        assert(!decision.congested);
        assert(decision.video_target_bps <= 10'000'000);
    }
    assert(decision.video_target_bps > reduced_video);

    // Feedback loss and static periods are not zero-loss evidence or permission
    // to probe. FEC allowance is cleared and the last safe video target stays.
    const auto held_video = decision.video_target_bps;
    now += 100ms;
    decision = controller.update(sample(now - 2s, 10'000'000, 0, 0, 0, 0, 0, true, true), now);
    assert(!decision.valid_feedback);
    assert(!decision.probing);
    assert(decision.fec_send_rate_bps == 0);
    assert(decision.video_target_bps == held_video);

    now += 100ms;
    decision = controller.update(sample(now, 0, 0, 0, 0, 0, 0, false, true, 0, 0), now);
    assert(decision.valid_feedback);
    assert(!decision.probing);
    assert(decision.fec_send_rate_bps == 0);
    assert(decision.video_target_bps == held_video);

    // Mandatory base parity consumes the same total parity ceiling as extra
    // protection; a tiny remaining rate budget cannot unlock full demand.
    Controller capped(10'000'000, start);
    for (int i = 0; i <= 5; ++i) {
        const auto tick = start + i * 100ms;
        const auto bounded = capped.update(sample(tick, 34'000'000, 30'430'000,
            1050, 100, 36, 0, true, true, 23'950'000), tick);
        assert(bounded.video_target_bps == 10'000'000);
        assert(bounded.fec_send_rate_bps >= 0 && bounded.fec_send_rate_bps <= 50'000);
    }
    const auto no_room = capped.update(sample(start + 600ms, 34'000'000, 30'430'000,
        1050, 100, 36, 0, true, true, 24'000'000), start + 600ms);
    assert(no_room.fec_send_rate_bps == 0);
    assert(no_room.video_target_bps == 10'000'000);

    // Actual video output may be below the user's target. The controller
    // probes from observed traffic, not target minus observed traffic.
    Controller low_output(10'000'000, start);
    auto low = low_output.update(sample(start, 4'800'000, 4'296'000,
        1050, 100, 36, 0, true, true, 800'000, 4'000'000), start);
    for (int i = 1; i <= 5; ++i) {
        const auto tick = start + i * 100ms;
        const auto sent = 4'800'000 + low.fec_send_rate_bps;
        low = low_output.update(sample(tick, sent, sent * 895 / 1000,
            1050, 100, 36, 0, true, true, 800'000, 4'000'000), tick);
        assert(low.video_target_bps == 10'000'000);
        assert(low.fec_send_rate_bps > 0);
        assert(low.fec_send_rate_bps + 800'000 <= 4'000'000 * 240 / 100);
    }

    // A pending allowance is not stable capacity. With no observed send
    // growth it cannot compound; a delivered increase confirms only the prior
    // level, and a later failed increase rolls back exactly to that level.
    Controller pending(10'000'000, start);
    pending.update(sample(start, 12'000'000, 10'740'000), start);
    const auto first_probe = pending.update(sample(start + 100ms, 12'000'000, 10'740'000), start + 100ms);
    assert(first_probe.fec_send_rate_bps > 0);
    const auto unspent = pending.update(sample(start + 200ms, 12'000'000, 10'740'000), start + 200ms);
    assert(unspent.fec_send_rate_bps == first_probe.fec_send_rate_bps);
    const auto accepted_sent = 12'000'000 + first_probe.fec_send_rate_bps;
    const auto accepted_received = accepted_sent * 895 / 1000;
    const auto next_probe = pending.update(sample(start + 300ms, accepted_sent, accepted_received), start + 300ms);
    assert(next_probe.fec_send_rate_bps > first_probe.fec_send_rate_bps);
    const auto failed_probe = pending.update(sample(start + 400ms,
        12'000'000 + next_probe.fec_send_rate_bps, accepted_received), start + 400ms);
    assert(!failed_probe.probing);
    assert(failed_probe.fec_send_rate_bps == first_probe.fec_send_rate_bps);
    assert(failed_probe.video_target_bps == 10'000'000);

    // A new successful manual target discards old adaptation evidence rather
    // than gradually restoring to the value from controller construction.
    pending.set_video_target_bps(6'000'000, start + 500ms);
    const auto manual = pending.update(sample(start + 500ms, 7'200'000, 6'444'000,
        1050, 100, 36, 0, true, true, 1'200'000, 6'000'000), start + 500ms);
    assert(manual.video_target_bps == 6'000'000);
    assert(manual.fec_send_rate_bps == 0);

    // Missing reports are not fresh zero-loss samples and cannot cause a
    // recovery step even if the caller continues ticking for many seconds.
    for (int i = 1; i <= 40; ++i) {
        now += 100ms;
        decision = controller.update(sample(now, 0, 0, 0, 0, 0, 0, true, false, 0, 0), now);
        assert(!decision.valid_feedback && !decision.probing);
        assert(decision.fec_send_rate_bps == 0);
        assert(decision.video_target_bps == held_video);
    }
}
