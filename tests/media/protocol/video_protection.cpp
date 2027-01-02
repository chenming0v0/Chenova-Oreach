// SPDX-License-Identifier: GPL-3.0-only
#include "../../../engine/host/video_protection.h"
#include <cassert>
#include <initializer_list>

using namespace std::chrono_literals;
using Clock = std::chrono::steady_clock;

static oreach::VideoFecRate::Sample path_sample(Clock::time_point at, unsigned gap = 0,
                                               bool failed = false) {
    oreach::VideoFecRate::Sample out;
    out.observed_at = at;
    out.sent_bps = 12'000'000;
    out.received_bps = 10'740'000;
    out.video_sent_bps = 10'000'000;
    out.base_fec_bps = 2'000'000;
    out.rtt_ms = 36;
    out.loss_basis_points = 1050;
    out.longest_gap_packets = gap;
    out.timed_out_frames = failed ? 1 : 0;
    out.has_video = out.valid_feedback = true;
    return out;
}

static int selected(oreach::VideoProtection &protection) {
    return protection.percentage(false, 20, 2, 20'000, 1000, 1000);
}

static void bounded_burst_memory() {
    const Clock::time_point start{};
    oreach::VideoProtection protection(10'000, 20, true, start);
    protection.update_path(path_sample(start), start);
    const auto random_plan = selected(protection);
    protection.update_path(path_sample(start + 100ms, 16, true), start + 100ms);
    const auto burst_plan = selected(protection);
    assert(burst_plan > random_plan);
    for (int i = 2; i <= 29; ++i) {
        const auto now = start + i * 100ms;
        protection.update_path(path_sample(now), now);
        assert(selected(protection) == burst_plan);
    }
    // A successfully recovered repeat is evidence that the burst path persists.
    protection.update_path(path_sample(start + 3s, 16), start + 3s);
    for (int i = 31; i <= 59; ++i) {
        const auto now = start + i * 100ms;
        protection.update_path(path_sample(now), now);
        assert(selected(protection) == burst_plan);
    }
    // No recurring burst evidence: decay all the way back to the random plan.
    int previous = burst_plan;
    for (int i = 60; i <= 200; ++i) {
        const auto now = start + i * 100ms;
        protection.update_path(path_sample(now), now);
        const auto current = selected(protection);
        assert(current <= previous);
        previous = current;
    }
    assert(previous == random_plan);
    // Common independent-loss gaps must not become an extra burst reserve.
    for (int i = 201; i <= 240; ++i) {
        const auto now = start + i * 100ms;
        protection.update_path(path_sample(now, 2, true), now);
        assert(selected(protection) == random_plan);
    }
}

static void adjacent_gap_and_timeout() {
    const Clock::time_point start{};
    oreach::VideoProtection protection(10'000, 20, true, start);
    protection.update_path(path_sample(start), start);
    const auto random_plan = selected(protection);
    protection.update_path(path_sample(start + 100ms, 16), start + 100ms);
    assert(selected(protection) == random_plan); // evidence waits for failure/repeat
    protection.update_path(path_sample(start + 200ms, 0, true), start + 200ms);
    assert(selected(protection) > random_plan);

    oreach::VideoProtection unrelated(10'000, 20, true, start);
    unrelated.update_path(path_sample(start, 16), start);
    unrelated.update_path(path_sample(start + 600ms, 0, true), start + 600ms);
    assert(selected(unrelated) == random_plan); // old gap is not this timeout
    unrelated.update_path(path_sample(start + 1s, 16), start + 1s);
    assert(selected(unrelated) > random_plan); // repeated long gap needs no failure
}

static void burst_resets_and_sender_limits() {
    const Clock::time_point start{};
    for (const unsigned reset : {0u, 1u, 2u}) {
        oreach::VideoProtection protection(10'000, 20, true, start);
        protection.update_path(path_sample(start, 16, true), start);
        const auto burst_plan = selected(protection);
        assert(burst_plan > 20);
        // Learning a burst does not bypass the sender's optional-packet budget.
        const auto limited = protection.percentage(false, 20, 2, 20'000, 1000, 0);
        assert(limited == 20 && protection.protection_limited());
        if (reset == 0) {
            protection.manual(10'000, [](int kbps) { return kbps; });
        } else if (reset == 1) {
            auto idle = path_sample(start + 100ms);
            idle.has_video = false;
            protection.update_path(idle, start + 100ms);
        } else {
            protection.tune([](int kbps) { return kbps; }, start + 600ms);
        }
        assert(selected(protection) < burst_plan);
    }
    // Pressure withdraws allowance, not a magically unlimited burst reservation.
    oreach::VideoProtection congested(10'000, 20, true, start);
    congested.update_path(path_sample(start, 16, true), start);
    // The production sender runs percentage() between feedback reports; this
    // publishes the retained block requirement consumed by the rate controller.
    // Without that step, later success-only samples advertise no demand at all.
    selected(congested);
    for (int i = 1; i <= 10; ++i) {
        const auto now = start + i * 100ms;
        const auto sent = 12'000'000 + congested.fec_send_rate_bps();
        auto sample = path_sample(now);
        sample.sent_bps = sent;
        sample.received_bps = sent * 895 / 1000;
        congested.update_path(sample, now);
        selected(congested);
    }
    const auto allowance = congested.fec_send_rate_bps();
    assert(allowance > 0);
    auto pressure = path_sample(start + 1100ms, 16, true);
    pressure.queue_delay_ms = 70;
    pressure.rtt_ms = 110;
    pressure.received_bps = 8'000'000;
    const auto decision = congested.update_path(pressure, start + 1100ms);
    assert(decision.congested && decision.fec_send_rate_bps <= allowance);
    assert(decision.video_target_bps == 10'000'000);
}

int main() {
    bounded_burst_memory();
    adjacent_gap_and_timeout();
    burst_resets_and_sender_limits();
    const Clock::time_point start{};
    oreach::VideoProtection protection(10'000, 20, true, start);
    int encoder_calls = 0;
    auto accept = [&encoder_calls](int kbps) { ++encoder_calls; return kbps; };

    // Stable delivery with raw loss and recovery demand should add FEC, not
    // pre-deduct it from the user's 10 Mbps pure-video encoder target.
    oreach::VideoFecRate::Decision decision;
    for (int i = 1; i <= 6; ++i) {
        const auto now = start + i * 100ms;
        oreach::VideoFecRate::Sample sample{
            .observed_at = now,
            .sent_bps = 12'500'000,
            .received_bps = 11'187'500,
            .video_sent_bps = 10'000'000,
            .base_fec_bps = 2'000'000,
            .rtt_ms = 36,
            .queue_delay_ms = 4,
            .loss_basis_points = 1'050,
            .unrecovered_basis_points = 100,
            .has_video = true,
            .valid_feedback = true,
        };
        decision = protection.update_path(sample, now);
    }
    assert(decision.valid_feedback && !decision.congested);
    assert(decision.fec_send_rate_bps > 0 && decision.video_target_bps == 10'000'000);
    assert(protection.fec_send_rate_bps() == decision.fec_send_rate_bps);
    assert(protection.percentage(false, 50, 2, 50 * 1024, 1024, 5'000) > 20);
    assert(!protection.tune(accept, start + 600ms));
    assert(encoder_calls == 0 && protection.current_kbps() == 10'000);

    // A separate stream owns independent feedback/allowance state. Its own
    // probe can be withdrawn on feedback loss without mutating the first stream.
    const auto first_stream_fec = protection.fec_send_rate_bps();
    oreach::VideoProtection isolated(10'000, 20, true, start);
    oreach::VideoFecRate::Decision isolated_decision;
    for (int i = 1; i <= 6; ++i) {
        const auto now = start + i * 100ms;
        oreach::VideoFecRate::Sample sample{
            .observed_at = now,
            .sent_bps = 12'000'000,
            .received_bps = 10'740'000,
            .video_sent_bps = 10'000'000,
            .base_fec_bps = 2'000'000,
            .rtt_ms = 36,
            .queue_delay_ms = 4,
            .loss_basis_points = 1'050,
            .unrecovered_basis_points = 100,
            .has_video = true,
            .valid_feedback = true,
        };
        isolated_decision = isolated.update_path(sample, now);
    }
    assert(isolated_decision.fec_send_rate_bps > 0);
    const auto isolated_fec_before_timeout = isolated.fec_send_rate_bps();
    assert(!isolated.tune(accept, start + 1'200ms));
    assert(isolated.fec_send_rate_bps() < isolated_fec_before_timeout);
    assert(isolated.current_kbps() == 10'000);
    assert(protection.fec_send_rate_bps() == first_stream_fec);
    // After the bounded withdrawal window, legacy reports can safely resume
    // protection-only adaptation while preserving the encoder target.
    assert(!isolated.tune(accept, start + 2'600ms));
    assert(isolated.fec_send_rate_bps() == 0 && isolated.current_kbps() == 10'000);
    isolated.sent(200);
    for (unsigned frame = 0; frame < 10; ++frame)
        isolated.report(frame, 0, 20, 4, 10, 2);
    isolated.ping(start + 2'900ms);
    assert(!isolated.tune(accept, start + 2'900ms));
    assert(isolated.percentage(false, 60) == 200);

    // Loss on its own is not congestion: keep delivery healthy and RTT/queue
    // stable while loss remains high, and verify the target stays unchanged.
    oreach::VideoFecRate::Sample loss_only{
        .observed_at = start + 700ms,
        .sent_bps = 12'500'000,
        .received_bps = 11'187'500,
        .video_sent_bps = 10'000'000,
        .base_fec_bps = 2'000'000,
        .rtt_ms = 36,
        .queue_delay_ms = 4,
        .loss_basis_points = 1'050,
        .unrecovered_basis_points = 100,
        .has_video = true,
        .valid_feedback = true,
    };
    decision = protection.update_path(loss_only, start + 700ms);
    assert(!decision.congested && decision.video_target_bps == 10'000'000);
    assert(!protection.tune(accept, start + 700ms));
    assert(encoder_calls == 0 && protection.current_kbps() == 10'000);

    // A genuine sustained capacity/queue signal may reduce the target gradually.
    for (int i = 0; i < 4; ++i) {
        const auto now = start + 1s + i * 500ms;
        oreach::VideoFecRate::Sample congested{
            .observed_at = now,
            .sent_bps = 14'000'000 + i * 500'000,
            .received_bps = 8'000'000,
            .video_sent_bps = 10'000'000,
            .base_fec_bps = 2'000'000,
            .rtt_ms = 70,
            .queue_delay_ms = 60,
            .loss_basis_points = 1'500,
            .unrecovered_basis_points = 100,
            .has_video = true,
            .valid_feedback = true,
        };
        decision = protection.update_path(congested, now);
    }
    assert(decision.congested && decision.video_target_bps < 10'000'000);
    assert(protection.tune(accept, start + 2'500ms));
    assert(encoder_calls == 1 && protection.current_kbps() == decision.video_target_bps / 1000);

    // Sustained healthy feedback gradually restores toward the user's latest
    // target; it does not jump back in one step.
    const auto reduced_target_bps = decision.video_target_bps;
    for (int i = 0; i < 8; ++i) {
        const auto now = start + 3s + i * 500ms;
        oreach::VideoFecRate::Sample healthy{
            .observed_at = now,
            .sent_bps = 12'500'000,
            .received_bps = 11'187'500,
            .video_sent_bps = 10'000'000,
            .base_fec_bps = 2'000'000,
            .rtt_ms = 36,
            .queue_delay_ms = 4,
            .loss_basis_points = 1'050,
            .unrecovered_basis_points = 0,
            .has_video = true,
            .valid_feedback = true,
        };
        decision = protection.update_path(healthy, now);
    }
    assert(decision.video_target_bps > reduced_target_bps);
    assert(decision.video_target_bps <= 10'000'000);
    assert(protection.tune(accept, start + 6'500ms));
    assert(protection.current_kbps() == decision.video_target_bps / 1000);

    // Legacy report/ping API remains callable for older peers. Its loss-driven
    // protection level cannot lower the pure video target or call the encoder.
    oreach::VideoProtection legacy(5'708, 20, true, start);
    int legacy_encoder_calls = 0;
    legacy.sent(200);
    for (unsigned frame = 0; frame < 10; ++frame)
        legacy.report(frame, 0, 20, 4, 10, 2);
    legacy.ping(start + 300ms);
    assert(!legacy.tune([&legacy_encoder_calls](int kbps) {
        ++legacy_encoder_calls;
        return kbps;
    }, start + 300ms));
    assert(legacy_encoder_calls == 0 && legacy.current_kbps() == 5'708);
    assert(legacy.percentage(false, 60) == 200);

    // Compatibility fallback for a peer without feedback keeps its base FEC
    // and the requested video target; stale/disabled reports are ignored.
    oreach::VideoProtection no_feedback(6'000, 20, false, start);
    no_feedback.sent(200);
    for (unsigned frame = 0; frame < 10; ++frame)
        no_feedback.report(frame, 0, 20, 4, 0, 0);
    no_feedback.ping(start + 300ms);
    assert(!no_feedback.tune(accept, start + 300ms));
    assert(no_feedback.manual(6'000, accept) == 6'000);
    assert(no_feedback.current_kbps() == 6'000);
    assert(no_feedback.fec_send_rate_bps() == 0);
    assert(no_feedback.percentage(false, 60) == 20);
}
