// SPDX-License-Identifier: GPL-3.0-only
#pragma once

#include <algorithm>
#include <chrono>
#include <cstdint>

namespace oreach {
// A small, transport-agnostic controller for extra FEC and gradual video
// adaptation. All rates are bits/second; video_target_bps is not a total
// network ceiling and FEC is accounted independently.
class VideoFecRate {
public:
    using Clock = std::chrono::steady_clock;

    struct Sample {
        Clock::time_point observed_at{};
        std::int64_t sent_bps = 0;        // accepted video + FEC in this window
        std::int64_t received_bps = 0;   // measured video + FEC received in this window
        std::int64_t video_sent_bps = 0; // accepted data-only video bytes in this window
        std::int64_t base_fec_bps = 0;   // accepted protocol-minimum/base parity rate
        std::int64_t rtt_ms = 0;
        std::int64_t queue_delay_ms = 0;
        unsigned loss_basis_points = 0;        // 10.5% is 1050
        unsigned unrecovered_basis_points = 0;
        unsigned longest_gap_packets = 0;
        unsigned timed_out_frames = 0;
        unsigned planned_extra_bp = 0; // extra/data ratio for the latest real block layout
        bool has_video = false;
        bool valid_feedback = false;
    };

    struct Decision {
        std::int64_t fec_send_rate_bps = 0; // extra parity rate above the mandatory/base FEC
        std::int64_t video_target_bps = 0;
        bool probing = false;
        bool valid_feedback = false;
        bool congested = false;
    };

private:
    std::int64_t requested_video_bps_;
    std::int64_t video_bps_;
    std::int64_t fec_bps_ = 0;
    std::int64_t stable_fec_bps_ = 0;
    std::int64_t previous_sent_bps_ = 0;
    std::int64_t previous_received_bps_ = 0;
    std::int64_t previous_video_sent_bps_ = 0;
    std::int64_t previous_base_fec_bps_ = 0;
    std::int64_t min_rtt_ms_ = 0;
    Clock::time_point last_observed_{};
    bool have_observation_ = false;
    unsigned previous_loss_basis_points_ = 0;
    bool have_loss_sample_ = false;
    Clock::time_point congestion_since_{};
    Clock::time_point last_pressure_{};
    Clock::time_point healthy_since_{};
    Clock::time_point last_video_step_{};
    Clock::time_point last_fec_step_{};
    Clock::time_point failure_free_since_{};
    bool failure_free_tracking_ = false;
    unsigned congestion_windows_ = 0;
    unsigned healthy_windows_ = 0;
    unsigned queue_high_windows_ = 0;

    static constexpr auto max_feedback_age = std::chrono::milliseconds(500);
    static constexpr auto probe_step_period = std::chrono::milliseconds(100);
    static constexpr auto video_step_period = std::chrono::milliseconds(500);

    static std::int64_t clamp_rate(std::int64_t value) {
        return std::max<std::int64_t>(0, value);
    }

public:
    explicit VideoFecRate(std::int64_t video_target_bps,
                          Clock::time_point now = Clock::now())
        : requested_video_bps_(clamp_rate(video_target_bps)),
          video_bps_(clamp_rate(video_target_bps)), last_video_step_(now),
          last_fec_step_(now) {}

    void set_video_target_bps(std::int64_t video_target_bps, Clock::time_point now = Clock::now()) {
        requested_video_bps_ = clamp_rate(video_target_bps);
        video_bps_ = requested_video_bps_;
        fec_bps_ = stable_fec_bps_ = 0;
        congestion_windows_ = healthy_windows_ = queue_high_windows_ = 0;
        failure_free_tracking_ = false;
        have_observation_ = have_loss_sample_ = false;
        min_rtt_ms_ = 0;
        last_video_step_ = last_fec_step_ = now;
    }

    Decision update(const Sample &sample, Clock::time_point now = Clock::now()) {
        Decision out;
        const bool fresh = sample.valid_feedback && sample.observed_at <= now &&
            now - sample.observed_at <= max_feedback_age;
        out.valid_feedback = fresh;

        // No video means no opportunity to test recovery. Discard any unused
        // allowance so a later keyframe cannot spend a static-period burst.
        if (!sample.has_video) {
            fec_bps_ = stable_fec_bps_ = 0;
            congestion_windows_ = healthy_windows_ = queue_high_windows_ = 0;
            failure_free_tracking_ = false;
            have_loss_sample_ = false;
            have_observation_ = false;
            min_rtt_ms_ = 0;

            out.video_target_bps = video_bps_;
            return out;
        }
        if (!fresh) {
            // A stale/disconnected receiver is not evidence of spare capacity.
            fec_bps_ = stable_fec_bps_ = 0;
            congestion_windows_ = healthy_windows_ = queue_high_windows_ = 0;
            failure_free_tracking_ = false;
            have_loss_sample_ = false;
            have_observation_ = false;
            min_rtt_ms_ = 0;

            out.video_target_bps = video_bps_;
            return out;
        }
        const bool has_previous_observation = have_observation_;
        if (has_previous_observation && sample.observed_at <= last_observed_) {
            // Repeated or out-of-order snapshots have no new sending allowance.
            out.fec_send_rate_bps = fec_bps_;
            out.video_target_bps = video_bps_;
            return out;
        }
        last_observed_ = sample.observed_at;
        have_observation_ = true;
        if (sample.rtt_ms > 0 && (!min_rtt_ms_ || sample.rtt_ms < min_rtt_ms_))
            min_rtt_ms_ = sample.rtt_ms;
        const bool rtt_rising = min_rtt_ms_ > 0 &&
            sample.rtt_ms > min_rtt_ms_ + std::max<std::int64_t>(20, min_rtt_ms_ / 2);
        const bool queue_high = sample.queue_delay_ms >= 50;
        queue_high_windows_ = queue_high ? queue_high_windows_ + 1 : 0;
        const bool persistent_queue = queue_high_windows_ >= 2;
        const bool loss_rising = have_loss_sample_ && sample.loss_basis_points > previous_loss_basis_points_ &&
            sample.loss_basis_points - previous_loss_basis_points_ >= 300;
        previous_loss_basis_points_ = sample.loss_basis_points;
        have_loss_sample_ = true;
        const auto sent = clamp_rate(sample.sent_bps);
        const auto received = clamp_rate(sample.received_bps);
        const auto video_sent = clamp_rate(sample.video_sent_bps);
        const auto base_fec = clamp_rate(sample.base_fec_bps);
        const auto probe_step = std::max<std::int64_t>(250'000, video_sent / 20);
        const auto max_total_fec_bps = std::max<std::int64_t>(0, video_sent * 240 / 100 - base_fec);
        const auto received_delta = received - std::min(received, previous_received_bps_);
        const auto sent_delta = sent - previous_sent_bps_;
        const auto video_delta = video_sent - previous_video_sent_bps_;
        const auto base_fec_delta = base_fec - previous_base_fec_bps_;
        const auto extra_parity_delta = sent_delta - video_delta - base_fec_delta;
        const auto received_extra_delta = std::max<std::int64_t>(0,
            received_delta - std::max<std::int64_t>(0, video_delta) -
            std::max<std::int64_t>(0, base_fec_delta));
        const bool delivery_followed = has_previous_observation && extra_parity_delta > 0 &&
            received_extra_delta >= extra_parity_delta / 2;
        const bool delivery_stalled = has_previous_observation && extra_parity_delta > 0 && !delivery_followed;
        const bool receive_fell = has_previous_observation && previous_received_bps_ > received &&
            previous_received_bps_ - received > std::max<std::int64_t>(50'000, previous_received_bps_ / 20);
        const bool probe_stalled = delivery_stalled || receive_fell;
        const bool congestion_signal = queue_high || rtt_rising || loss_rising;
        const bool recovery_demand = sample.unrecovered_basis_points || sample.timed_out_frames;
        // Once delivery is healthy, probe toward the actual block requirement.
        // A quiet window can mean the existing parity was useful.
        const auto planned = video_sent * std::min(24000u, sample.planned_extra_bp) / 10000;
        const bool needs_protection = recovery_demand || fec_bps_ < planned;
        const bool congested = (probe_stalled && congestion_signal) || persistent_queue ||
            (rtt_rising && (recovery_demand || (needs_protection && sample.queue_delay_ms >= 25)));
        // Backing off parity may briefly drain the queue. Repeated pressure
        // during the next few reports is part of the same capacity episode.
        if (congestion_windows_ && now - last_pressure_ > std::chrono::milliseconds(800))
            congestion_windows_ = 0;
        if (probe_stalled) {
            fec_bps_ = stable_fec_bps_;
        } else if (delivery_followed && !congestion_signal) {
            // Confirm the prior probe only after a later independent window
            // confirms delivery growth without rising congestion signals.
            stable_fec_bps_ = fec_bps_;
        }
        stable_fec_bps_ = std::min(stable_fec_bps_, max_total_fec_bps);
        const auto max_extra_fec_bps = std::min(max_total_fec_bps, stable_fec_bps_ + probe_step);
        fec_bps_ = std::min(fec_bps_, max_extra_fec_bps);
        previous_sent_bps_ = sent;
        previous_received_bps_ = received;
        previous_video_sent_bps_ = video_sent;
        previous_base_fec_bps_ = base_fec;
        out.congested = congested;

        if (congested) {
            last_pressure_ = now;
            healthy_windows_ = 0;
            healthy_since_ = Clock::time_point{};
            failure_free_since_ = Clock::time_point{};
            failure_free_tracking_ = false;
            if (congestion_windows_++ == 0) {
                congestion_since_ = now;
                // Stop and progressively withdraw optional parity while the
                // path remains congested; do not preserve a stale high plateau.
                fec_bps_ = stable_fec_bps_;
            }
            if (now - last_fec_step_ >= probe_step_period) {
                stable_fec_bps_ = std::max<std::int64_t>(0, stable_fec_bps_ -
                    std::max<std::int64_t>(100'000, stable_fec_bps_ / 5));
                fec_bps_ = std::min(fec_bps_, stable_fec_bps_);
                last_fec_step_ = now;
            }
            if (congestion_windows_ >= 3 && now - congestion_since_ >= std::chrono::seconds(1) &&
                now - last_video_step_ >= video_step_period && video_bps_ > 100'000) {
                video_bps_ = std::max<std::int64_t>(100'000, video_bps_ * 95 / 100);
                last_video_step_ = now;
            }
        } else {
            if (healthy_windows_++ == 0) healthy_since_ = now;
            // Add only useful FEC, and only while actual recovery demand exists.
            if (needs_protection && !probe_stalled && !rtt_rising && !queue_high &&
                now - healthy_since_ >= probe_step_period && now - last_fec_step_ >= probe_step_period) {
                fec_bps_ = std::min(max_extra_fec_bps, fec_bps_ + probe_step);
                last_fec_step_ = now;
            }
            if (recovery_demand) {
                failure_free_since_ = Clock::time_point{};
                failure_free_tracking_ = false;
            } else if (!failure_free_tracking_) {
                failure_free_since_ = now;
                failure_free_tracking_ = true;
            }
            if (!recovery_demand && fec_bps_ > planned && healthy_windows_ >= 5 &&
                failure_free_tracking_ &&
                now - failure_free_since_ >= std::chrono::seconds(3) &&
                now - last_fec_step_ >= std::chrono::milliseconds(500)) {
                // Hold useful protection for several clean seconds, then trim gently.
                fec_bps_ = std::max<std::int64_t>(planned, fec_bps_ -
                    std::max<std::int64_t>(10'000, fec_bps_ / 20));
                stable_fec_bps_ = std::min(stable_fec_bps_, fec_bps_);
                last_fec_step_ = now;
            }
            // Restore the encoding goal slowly; FEC remains an independent add-on.
            if (healthy_windows_ >= 5 && now - healthy_since_ >= std::chrono::seconds(3) &&
                now - last_video_step_ >= std::chrono::seconds(1) &&
                video_bps_ < requested_video_bps_) {
                video_bps_ = std::min(requested_video_bps_, video_bps_ +
                    std::max<std::int64_t>(25'000, video_bps_ / 100));
                last_video_step_ = now;
            }
        }
        out.fec_send_rate_bps = fec_bps_;
        out.video_target_bps = video_bps_;
        out.probing = !probe_stalled && !congested && needs_protection && fec_bps_ > stable_fec_bps_;
        return out;
    }
};
} // namespace oreach
