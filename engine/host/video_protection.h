// SPDX-License-Identifier: GPL-3.0-only
#pragma once

#include "video_fec_blocks.h"
#include "video_fec_rate.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <mutex>
#include <optional>
#include <limits>

namespace oreach {
class VideoProtection {
    enum class Level { normal, guarded, rescue };
    using Clock = std::chrono::steady_clock;
    struct ReportedFrame {
        std::uint32_t frame = 0;
        unsigned blocks = 0;
    };

    const int base_fec_;
    const bool enabled_;
    std::atomic<Level> desired_{Level::normal}, active_{Level::normal};
    std::atomic<unsigned> sent_data_{0};

    // The legacy report window is retained for peers without the aggregate
    // feedback path. It must not be mixed with the modern rate-controller data.
    std::array<ReportedFrame, 32> recent_{};
    unsigned reported_data_ = 0, missing_data_ = 0, reports_ = 0, failed_blocks_ = 0;
    int improving_windows_ = 0;
    Clock::time_point window_start_;
    Clock::time_point last_legacy_feedback_{};

    // Android manual bitrate changes and capture callbacks can touch the encoder
    // concurrently. The strategy is protected by the same lock.
    mutable std::mutex encoder_mutex_;
    mutable std::mutex send_mutex_;
    int normal_kbps_, current_kbps_;
    Clock::time_point retry_after_{};
    int clamped_request_kbps_ = 0;
    std::optional<VideoFecRate> rate_;
    unsigned filtered_loss_ = 0;
    mutable std::atomic<unsigned> planned_extra_bp_{0};
    bool modern_feedback_ = false;
    Clock::time_point last_path_update_{};
    Clock::time_point last_feedback_observed_{};
    Clock::time_point last_expiry_update_{};
    std::atomic<std::int64_t> fec_send_rate_bps_{0};
    std::atomic<std::int64_t> desired_video_target_bps_{0};
    std::atomic<unsigned> loss_basis_points_{0};
    std::atomic<unsigned> recent_gap_packets_{0};
    Clock::time_point gap_evidence_at_{}, gap_decay_at_{}, pending_gap_at_{};
    unsigned pending_gap_ = 0;
    mutable std::atomic<bool> protection_limited_{false};

    struct SentPacket {
        std::uint16_t sequence = 0;
        std::uint64_t bytes = 0;
        Clock::time_point sent_at{};
        bool attempted = false;
        bool accepted = false;
        bool parity = false;
        bool base_parity = false;
    };
    static constexpr std::size_t sent_history_size = 4096;
    std::array<SentPacket, sent_history_size> sent_history_{};
    std::atomic<std::uint64_t> generated_bytes_{0}, encoded_bytes_{0};
    std::atomic<unsigned> queue_delay_ms_{0};

    void clear_gap_memory() {
        recent_gap_packets_.store(0, std::memory_order_relaxed);
        gap_evidence_at_ = gap_decay_at_ = pending_gap_at_ = Clock::time_point{};
        pending_gap_ = 0;
    }

    void remember_gap(const VideoFecRate::Sample &sample, unsigned loss,
                      bool congested, Clock::time_point now) {
        if (!sample.has_video) {
            clear_gap_memory();
            return;
        }
        auto held = recent_gap_packets_.load(std::memory_order_relaxed);
        const auto gap = std::min(254u, sample.longest_gap_packets);
        // A normal independent-loss run must not become an additional,
        // self-refreshing burst budget. A union bound across the largest
        // correlatable receive range uses the existing ordinary failure target,
        // not a threshold chosen for particular burst sizes or replay seeds.
        long double random_run_bound = sent_history_size;
        for (unsigned i = 0; i < gap; ++i) random_run_bound *= loss / 10000.0L;
        const bool burst_evidence = gap != 0 && random_run_bound <=
            VideoFecBlocks::ordinary_failure_ppm / 1000000.0L;
        const bool failed = sample.unrecovered_basis_points || sample.timed_out_frames;
        if (!congested) {
            unsigned confirmed = 0;
            if (burst_evidence) {
                const bool repeated = pending_gap_ && now - pending_gap_at_ <= std::chrono::seconds(3);
                if (failed || held || repeated) confirmed = gap;
                pending_gap_ = gap;
                pending_gap_at_ = now;
            }
            // Sequence gaps and final frame timeout events can be settled in
            // adjacent reports. Correlate only within the feedback freshness
            // horizon, never attach an old gap to an unrelated later timeout.
            if (failed && pending_gap_ && now - pending_gap_at_ <= std::chrono::milliseconds(500))
                confirmed = std::max(confirmed, pending_gap_);
            if (confirmed && confirmed >= held) {
                held = confirmed;
                gap_evidence_at_ = gap_decay_at_ = now;
            }
        }
        if (held && now - gap_evidence_at_ >= std::chrono::seconds(3) &&
            now - gap_decay_at_ >= std::chrono::milliseconds(500)) {
            // One isolated observation has a finite lifetime. Congestion never
            // renews it; the independent rate controller withdraws send credits.
            held -= std::max(1u, held / 5);
            gap_decay_at_ = now;
        }
        if (pending_gap_ && now - pending_gap_at_ > std::chrono::seconds(3)) pending_gap_ = 0;
        recent_gap_packets_.store(held, std::memory_order_relaxed);
    }

    int fec(Level level, bool key) const {
        if (level == Level::normal) return base_fec_;
        const int extra = level == Level::rescue ? (key ? 240 : 200) : (key ? 120 : 80);
        return std::max(base_fec_, extra);
    }

public:
    struct SentWindow {
        std::uint64_t accepted_bytes = 0;
        std::uint64_t accepted_data_bytes = 0;
        std::uint64_t accepted_parity_bytes = 0;
        std::uint64_t accepted_base_parity_bytes = 0;
        std::uint32_t attempted_packets = 0;
        std::uint32_t accepted_packets = 0;
        std::uint64_t send_span_us = 0;
        Clock::time_point first_sent_at{}, last_sent_at{};
        bool complete = false;
    };

    VideoProtection(int normal_kbps, int base_fec, bool feedback, Clock::time_point now = Clock::now()) :
        base_fec_(std::max(0, base_fec)), enabled_(feedback && base_fec > 0 && normal_kbps > 0),
        window_start_(now), normal_kbps_(std::max(0, normal_kbps)), current_kbps_(std::max(0, normal_kbps)),
        rate_(std::in_place, static_cast<std::int64_t>(std::max(0, normal_kbps)) * 1000, now) {}

    // Legacy packet/report hooks remain available for old peers. `sent` is a
    // legacy data-shard count, not a modern byte-rate measurement.
    void sent(unsigned data) {
        if (enabled_) sent_data_.fetch_add(data, std::memory_order_relaxed);
    }

    void report(std::uint32_t frame, unsigned block, unsigned data, unsigned parity,
                unsigned received_data, unsigned received_parity) {
        if (!enabled_ || block >= 4 || data == 0 || data > 255 || parity > 255 - data ||
            received_data > data || received_parity > parity) return;
        auto &entry = recent_[frame % recent_.size()];
        if (entry.frame != frame) entry = {frame, 0};
        const auto bit = 1u << block;
        if (entry.blocks & bit) return;
        entry.blocks |= bit;
        reported_data_ += data;
        // Once Moonlight can decode, parity still in flight is not packet loss.
        missing_data_ += data - received_data;
        ++reports_;
        if (received_data + received_parity < data) ++failed_blocks_;
    }

    void ping(Clock::time_point now = Clock::now()) {
        using namespace std::chrono_literals;
        if (!enabled_ || now - window_start_ < 300ms) return;
        window_start_ = now;
        const auto sent = sent_data_.exchange(0, std::memory_order_relaxed);
        const auto denominator = std::max(sent, reported_data_);
        const auto loss = denominator ? static_cast<std::uint64_t>(missing_data_) * 100 / denominator : 0;
        const bool severe = reports_ >= 2 && (loss >= 28 ||
            (failed_blocks_ >= 3 && loss >= 12 && static_cast<std::uint64_t>(missing_data_) * 100 >=
                static_cast<std::uint64_t>(reported_data_) * 35));
        const bool guarded = reports_ >= 2 && loss >= 10;
        const bool has_reports = reports_ != 0;
        reported_data_ = missing_data_ = reports_ = failed_blocks_ = 0;
        if (!has_reports) {
            improving_windows_ = 0;
            if (last_legacy_feedback_ != Clock::time_point{} && now - last_legacy_feedback_ >= 2s)
                desired_.store(Level::normal);
            return;
        }
        last_legacy_feedback_ = now;
        if (!denominator) return;

        auto level = desired_.load();
        if (severe || (guarded && level == Level::normal)) {
            desired_.store(severe ? Level::rescue : Level::guarded);
            improving_windows_ = 0;
        } else if (level != Level::normal && loss < (level == Level::rescue ? 15u : 5u)) {
            if (++improving_windows_ >= 4) {
                desired_.store(level == Level::rescue ? Level::guarded : Level::normal);
                improving_windows_ = 0;
            }
        } else {
            improving_windows_ = 0;
        }
    }

    // Modern receive feedback and sender measurements must describe the same
    // window; sent_bps/received_bps include video+FEC. Loss alone never reduces
    // the video target. The returned FEC rate is additive to that target.
    VideoFecRate::Decision update_path(const VideoFecRate::Sample &sample,
                                       Clock::time_point now = Clock::now()) {
        std::lock_guard lock(encoder_mutex_);
        if (!enabled_) {
            VideoFecRate::Decision disabled;
            disabled.video_target_bps = static_cast<std::int64_t>(current_kbps_) * 1000;
            return disabled;
        }
        const bool fresh = sample.valid_feedback && sample.observed_at <= now &&
            now - sample.observed_at <= std::chrono::milliseconds(500);
        if (!fresh || (modern_feedback_ && sample.observed_at <= last_feedback_observed_)) {
            VideoFecRate::Decision held;
            held.video_target_bps = static_cast<std::int64_t>(current_kbps_) * 1000;
            held.fec_send_rate_bps = fec_send_rate_bps();
            return held; // tune() owns bounded expiry; invalid reports are not samples.
        }
        // Smooth noisy 100 ms estimates over roughly a second. A small
        // safety margin covers sampling error on sustained lossy paths.
        const auto raw_loss = std::min(10000u, sample.loss_basis_points);
        const auto smooth = modern_feedback_ ? (9 * filtered_loss_ + raw_loss + 5) / 10 : raw_loss;
        filtered_loss_ = smooth;
        modern_feedback_ = true;
        last_feedback_observed_ = sample.observed_at;
        active_.store(Level::normal);
        last_path_update_ = last_expiry_update_ = now;
        auto observed = sample;
        observed.loss_basis_points = smooth;
        observed.planned_extra_bp = planned_extra_bp_.load(std::memory_order_relaxed);
        observed.queue_delay_ms = std::max<std::int64_t>(sample.queue_delay_ms, queue_delay_ms());
        auto decision = rate_->update(observed, now);
        fec_send_rate_bps_.store(enabled_ ? decision.fec_send_rate_bps : 0, std::memory_order_relaxed);
        desired_video_target_bps_.store(decision.video_target_bps, std::memory_order_relaxed);
        const auto planning_loss = std::min(10000u, smooth + smooth / 5);
        loss_basis_points_.store(planning_loss, std::memory_order_relaxed);
        remember_gap(sample, planning_loss, decision.congested, now);
        return decision;
    }

    std::int64_t fec_send_rate_bps() const {
        return fec_send_rate_bps_.load(std::memory_order_relaxed);
    }

    void record_generated(unsigned data, unsigned parity, std::size_t packet_bytes) {
        generated_bytes_.fetch_add((static_cast<std::uint64_t>(data) + parity) * packet_bytes,
                                   std::memory_order_relaxed);
    }

    void record_encoded(std::size_t bytes) {
        encoded_bytes_.fetch_add(bytes, std::memory_order_relaxed);
    }

    void record_queue_delay(unsigned milliseconds) {
        queue_delay_ms_.store(milliseconds, std::memory_order_relaxed);
    }

    unsigned queue_delay_ms() const {
        return queue_delay_ms_.load(std::memory_order_relaxed);
    }

    // Record each socket submission outcome under its RTP sequence. The
    // feedback consumer can then correlate receiver ranges with actual bytes.
    void record_send(std::uint16_t sequence, bool parity, std::size_t bytes, bool accepted,
                     Clock::time_point now = Clock::now(), bool base_parity = false) {
        std::lock_guard lock(send_mutex_);
        auto &entry = sent_history_[sequence % sent_history_size];
        entry = {sequence, static_cast<std::uint64_t>(bytes), now, true, accepted, parity, base_parity};
    }

    // Sequence ranges are inclusive and may wrap at uint16. `complete` is
    // false if a sequence has fallen out of the bounded history or is outside
    // the requested receive window. Only accepted bytes contribute to rate.
    SentWindow sent_window(std::uint16_t first_sequence, std::uint16_t last_sequence,
                           Clock::time_point window_start, Clock::time_point window_end) const {
        SentWindow result;
        const auto count = static_cast<std::uint16_t>(last_sequence - first_sequence) + 1u;
        if (count > sent_history_size || window_end <= window_start) return result;
        std::lock_guard lock(send_mutex_);
        result.complete = true;
        for (unsigned offset = 0; offset < count; ++offset) {
            const auto sequence = static_cast<std::uint16_t>(first_sequence + offset);
            const auto &entry = sent_history_[sequence % sent_history_size];
            if (!entry.attempted || entry.sequence != sequence || entry.sent_at < window_start || entry.sent_at > window_end) {
                result.complete = false;
                continue;
            }
            ++result.attempted_packets;
            if (!entry.accepted) continue;
            ++result.accepted_packets;
            result.accepted_bytes += entry.bytes;
            if (entry.parity) result.accepted_parity_bytes += entry.bytes;
            if (entry.parity && entry.base_parity) result.accepted_base_parity_bytes += entry.bytes;
            if (!entry.parity) result.accepted_data_bytes += entry.bytes;
        }
        return result;
    }

    // Range correlation needs no synchronized receiver clock. The report's
    // interval_us supplies rate normalization; the range supplies matching
    // sender bytes, including packets lost before the receiver saw them.
    SentWindow sent_window(std::uint16_t first_sequence, std::uint16_t last_sequence,
                           std::uint32_t interval_us) const {
        SentWindow result;
        const auto count = static_cast<std::uint16_t>(last_sequence - first_sequence) + 1u;
        if (interval_us == 0 || count > sent_history_size) return result;
        std::lock_guard lock(send_mutex_);
        result.complete = true;
        Clock::time_point first_sent{}, last_sent{};
        for (unsigned offset = 0; offset < count; ++offset) {
            const auto sequence = static_cast<std::uint16_t>(first_sequence + offset);
            const auto &entry = sent_history_[sequence % sent_history_size];
            if (!entry.attempted || entry.sequence != sequence) {
                result.complete = false;
                continue;
            }
            if (offset == 0) first_sent = entry.sent_at;
            last_sent = entry.sent_at;
            ++result.attempted_packets;
            if (!entry.accepted) continue;
            ++result.accepted_packets;
            result.accepted_bytes += entry.bytes;
            if (entry.parity) result.accepted_parity_bytes += entry.bytes;
            if (entry.parity && entry.base_parity) result.accepted_base_parity_bytes += entry.bytes;
            if (!entry.parity) result.accepted_data_bytes += entry.bytes;
        }
        result.first_sent_at = first_sent;
        result.last_sent_at = last_sent;
        if (last_sent < first_sent) result.complete = false;
        else result.send_span_us = static_cast<std::uint64_t>(
            std::chrono::duration_cast<std::chrono::microseconds>(last_sent - first_sent).count());
        return result;
    }

    // The first two parameters retain the legacy API. Modern callers provide
    // exact byte geometry and an explicit extra-packet allowance from the
    // sender's bounded credits. Minimum parity affects the actual block split.
    int percentage(bool key, std::size_t data_packets, unsigned minimum_parity_packets = 0,
                   std::size_t payload_bytes = 0, std::size_t blocksize = 0,
                   unsigned max_extra_parity_packets = 0) const {
        const unsigned base = static_cast<unsigned>(std::clamp(fec(active_.load(), key), 0, 255));
        if (!enabled_ || data_packets == 0 || data_packets > 1020) {
            protection_limited_.store(false, std::memory_order_relaxed);
            return static_cast<int>(base);
        }
        if (blocksize == 0 || payload_bytes == 0) { blocksize = 1; payload_bytes = data_packets; }
        if (minimum_parity_packets >= 255 || payload_bytes > 1020 * blocksize) {
            protection_limited_.store(true, std::memory_order_relaxed);
            return static_cast<int>(base);
        }
        const unsigned loss = loss_basis_points_.load(std::memory_order_relaxed);
        const unsigned limit = key ? 240u : 200u;
        if (base > limit) {
            protection_limited_.store(false, std::memory_order_relaxed);
            return static_cast<int>(base);
        }
        // Shared planner owns exact percentage-dependent block layout and the
        // cached probability target/sufficiency calculation.
        const auto recovery_floor = recent_gap_packets_.load(std::memory_order_relaxed);
        const auto plan = VideoFecBlocks::frame_plan(payload_bytes, blocksize, loss, key, base,
                                                      minimum_parity_packets, recovery_floor);
        if (!plan.valid()) {
            protection_limited_.store(true, std::memory_order_relaxed);
            return static_cast<int>(base);
        }
        const auto parity_count = [&](unsigned percent) {
            const auto blocks = VideoFecBlocks::frame_blocks(payload_bytes, blocksize, percent,
                                                              minimum_parity_packets);
            if (!blocks.valid()) return std::numeric_limits<unsigned>::max();
            unsigned total = 0;
            for (unsigned i = 0; i < blocks.count; ++i) {
                const unsigned k = blocks.data_packets[i];
                total += percent == 0 ? 0u : std::max(minimum_parity_packets,
                    (k * percent + 99u) / 100u);
            }
            return total;
        };
        const unsigned base_total = parity_count(base);
        const unsigned planned_total = parity_count(plan.percentage);
        if (!key && planned_total != std::numeric_limits<unsigned>::max()) {
            const auto extra = planned_total > base_total ? planned_total - base_total : 0u;
            planned_extra_bp_.store(static_cast<unsigned>((extra * 10000u + data_packets - 1) / data_packets),
                                    std::memory_order_relaxed);
        }
        unsigned selected = base;
        if (base_total != std::numeric_limits<unsigned>::max()) {
            for (unsigned percent = base; percent <= plan.percentage; ++percent) {
                const unsigned total = parity_count(percent);
                if (total == std::numeric_limits<unsigned>::max()) break;
                const unsigned extra = total > base_total ? total - base_total : 0u;
                if (extra <= max_extra_parity_packets) selected = percent;
            }
        }
        protection_limited_.store(!plan.target_met || selected < plan.percentage,
                                  std::memory_order_relaxed);
        return static_cast<int>(selected);
    }

    bool protection_limited() const {
        return protection_limited_.load(std::memory_order_relaxed);
    }
    // Encoder bitrate is always the pure video target; FEC is additive and is
    // never pre-deducted here. Existing callers keep the same method signatures.
    int current_kbps() const {
        std::lock_guard lock(encoder_mutex_);
        return current_kbps_;
    }

    template<class Apply>
    int manual(int normal_kbps, Apply apply) {
        std::lock_guard lock(encoder_mutex_);
        const int requested = std::max(0, normal_kbps);
        const int accepted = apply(requested);
        if (accepted > 0) {
            normal_kbps_ = requested;
            current_kbps_ = accepted;
            clamped_request_kbps_ = 0;
            retry_after_ = Clock::time_point{};
            rate_->set_video_target_bps(static_cast<std::int64_t>(requested) * 1000);
            modern_feedback_ = false;
            planned_extra_bp_.store(0, std::memory_order_relaxed);
            fec_send_rate_bps_.store(0, std::memory_order_relaxed);
            desired_video_target_bps_.store(static_cast<std::int64_t>(requested) * 1000, std::memory_order_relaxed);
            clear_gap_memory();
            loss_basis_points_.store(0, std::memory_order_relaxed);
        }
        return accepted;
    }

    // Returns true only when the encoder target changed. In modern mode, FEC
    // decisions never invoke the encoder callback, so callers must not request
    // an IDR for a protection-only update. Legacy level changes update FEC
    // without an encoder callback or an IDR signal.
    template<class Apply>
    bool tune(Apply apply, Clock::time_point now = Clock::now()) {
        std::lock_guard lock(encoder_mutex_);
        if (modern_feedback_) {
            if (!rate_) return false;
            // Capture threads call tune even when no control report arrives.
            // Actively expire the probe instead of retaining a stale allowance.
            if (now - last_path_update_ >= std::chrono::milliseconds(500) &&
                now - last_expiry_update_ >= std::chrono::milliseconds(100)) {
                last_expiry_update_ = now;
                clear_gap_memory();
                const auto expired = rate_->update(VideoFecRate::Sample{}, now);
                const auto previous_fec = fec_send_rate_bps_.load(std::memory_order_relaxed);
                const auto withdrawing_fec = now - last_path_update_ >= std::chrono::seconds(2) ? 0 : previous_fec * 4 / 5;
                fec_send_rate_bps_.store(std::max(expired.fec_send_rate_bps, withdrawing_fec), std::memory_order_relaxed);
                desired_video_target_bps_.store(expired.video_target_bps, std::memory_order_relaxed);
                if (now - last_path_update_ >= std::chrono::seconds(2)) {
                    modern_feedback_ = false;
                    planned_extra_bp_.store(0, std::memory_order_relaxed);
                    loss_basis_points_.store(0, std::memory_order_relaxed);
                    clear_gap_memory();
                    active_.store(Level::normal);
                    desired_.store(Level::normal);
                }
            }
            const int kbps = static_cast<int>(desired_video_target_bps_.load(std::memory_order_relaxed) / 1000);
            if (kbps <= 0 || kbps == current_kbps_ || kbps == clamped_request_kbps_ || now < retry_after_) return false;
            const int previous_kbps = current_kbps_;
            const int accepted = apply(kbps);
            if (accepted <= 0) {
                retry_after_ = now + std::chrono::seconds(2);
                return false;
            }
            current_kbps_ = accepted;
            // Drivers can accept a nearby target (or retain the old actual
            // value). Latch that request so capture cannot rebuild every frame.
            clamped_request_kbps_ = accepted != kbps ? kbps : 0;
            if (accepted != kbps) retry_after_ = now + std::chrono::seconds(2);
            return current_kbps_ != previous_kbps;
        }
        if (!enabled_ || desired_.load() == active_.load()) return false;
        const auto next = desired_.load(), previous = active_.load();
        if (next == previous || now < retry_after_) return false;
        if (next < previous) active_.store(next);
        const int accepted = current_kbps_;
        if (accepted <= 0) {
            active_.store(previous);
            retry_after_ = now + std::chrono::seconds(2);
            return false;
        }
        active_.store(next);
        return false;
    }
};
}
