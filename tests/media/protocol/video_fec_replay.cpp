// SPDX-License-Identifier: GPL-3.0-only
// Deterministic RS/controller replay using production VideoProtection decisions.
// Outputs are synthetic model estimates, not network/codec/decoder measurements.
#include "../../../engine/host/video_protection.h"

#include <algorithm>
#include <array>
#include <chrono>
#include <cstdint>
#include <iomanip>
#include <iostream>
#include <string_view>

using namespace std::chrono_literals;
using Clock = oreach::VideoFecRate::Clock;

namespace {
constexpr std::int64_t requested_video_bps = 10'000'000;
constexpr std::int64_t high_capacity_bps = 30'000'000;
constexpr std::int64_t low_capacity_bps = 12'000'000;
constexpr unsigned fps = 60;
constexpr unsigned duration_seconds = 300;
constexpr unsigned frames_per_window = 6;
constexpr unsigned nominal_data_packets = 20;
constexpr unsigned packet_bytes = 1000;
constexpr unsigned base_percent = 20;
constexpr unsigned min_parity_packets = 2;
constexpr unsigned target_loss_basis_points = 1050;

struct Scenario {
    std::string_view name;
    std::uint32_t seed;
    unsigned burst_packets;
};

std::uint32_t mix(std::uint32_t seed, std::uint64_t frame, unsigned packet, bool parity) {
    std::uint32_t x = seed ^ static_cast<std::uint32_t>(frame * 0x9e3779b9u) ^
                      (packet * 0x85ebca6bu) ^ (parity ? 0xc2b2ae35u : 0u);
    x ^= x << 13;
    x ^= x >> 17;
    x ^= x << 5;
    return x;
}

bool data_lost(const Scenario& scenario, std::uint64_t frame, unsigned packet,
               unsigned random_threshold, unsigned capacity_drop_basis_points) {
    if (frame % fps == 0 && packet < scenario.burst_packets) return true;
    return mix(scenario.seed, frame, packet, false) % 10'000 < random_threshold ||
        mix(scenario.seed ^ 0x6d2b79f5u, frame, packet, false) % 10'000 < capacity_drop_basis_points;
}

bool parity_lost(const Scenario& scenario, std::uint64_t frame, unsigned block,
                 unsigned packet, unsigned capacity_drop_basis_points) {
    const unsigned slot = block * 256u + packet;
    return mix(scenario.seed ^ 0xa511e9b3u, frame, slot, true) % 10'000 < target_loss_basis_points ||
        mix(scenario.seed ^ 0x6d2b79f5u, frame, slot, true) % 10'000 < capacity_drop_basis_points;
}

struct Layout {
    std::array<unsigned, 4> data{};
    std::array<unsigned, 4> parity{};
    unsigned count = 0;
    unsigned total_parity = 0;
    bool valid = false;
};

// Mirror Sunshine's percentage-dependent max-data-shards split and aligned
// blocks rather than treating a frame as one generic K/R block.
Layout layout_for(unsigned packets, unsigned percent, unsigned minimum_parity) {
    Layout result;
    if (packets == 0 || packets > 1020 || minimum_parity >= 255) return result;
    unsigned max_data = 25500u / (100u + percent);
    if (percent) max_data = std::min(max_data, 255u - minimum_parity);
    if (!max_data) return result;
    result.count = (packets + max_data - 1) / max_data;
    if (result.count == 0 || result.count > 4) return result;
    const auto payload_bytes = static_cast<std::uint64_t>(packets) * packet_bytes;
    const auto blocksize = static_cast<std::uint64_t>(packet_bytes);
    const auto aligned = ((payload_bytes / result.count + blocksize - 1) / blocksize) * blocksize;
    if ((result.count - 1) * aligned >= payload_bytes) return Layout{};
    for (unsigned i = 0; i < result.count; ++i) {
        const auto bytes = i + 1 == result.count ? payload_bytes - i * aligned : aligned;
        const auto k = static_cast<unsigned>((bytes + blocksize - 1) / blocksize);
        const auto r = percent ? std::max(minimum_parity, (k * percent + 99u) / 100u) : 0u;
        if (!k || k + r > 255) return Layout{};
        result.data[i] = k;
        result.parity[i] = r;
        result.total_parity += r;
    }
    result.valid = true;
    return result;
}

struct Outcome {
    std::uint64_t data_lost = 0;
    std::uint64_t data_total = 0;
    std::uint64_t legacy_failed_frames = 0;
    std::uint64_t adaptive_failed_frames = 0;
    std::uint64_t legacy_parity_packets = 0;
    std::uint64_t adaptive_parity_packets = 0;
    std::int64_t min_adaptive_video_bps = requested_video_bps;
    std::int64_t peak_extra_allowance_bps = 0;
    std::int64_t max_adaptive_queue_ms = 0;
};

Outcome replay(const Scenario& scenario) {
    const Clock::time_point start{};
    // Production legacy report/ping chooses 20/80/200% FEC. The historical
    // encoder derating is modelled separately; current tune() does not couple
    // FEC-only changes to an encoder callback.
    oreach::VideoProtection legacy(10'000, base_percent, true, start);
    oreach::VideoProtection adaptive(10'000, base_percent, true, start);
    Outcome result;
    const auto frame_count = static_cast<std::uint64_t>(duration_seconds) * fps;
    const auto total_data_packets = frame_count * nominal_data_packets;
    const auto forced_bursts = static_cast<std::uint64_t>(duration_seconds) * scenario.burst_packets;
    const auto random_threshold = static_cast<unsigned>(
        (target_loss_basis_points * total_data_packets - forced_bursts * 10'000) /
        (total_data_packets - forced_bursts));

    std::int64_t extra_tokens_bits = 0;
    std::int64_t adaptive_queue_ms = 0;
    std::int64_t legacy_queue_ms = 0;
    unsigned legacy_percent = base_percent;
    std::int64_t legacy_video_bps = requested_video_bps;

    for (unsigned window = 0; window < duration_seconds * 10; ++window) {
        const auto capacity = window >= 1200 && window < 2400
            ? low_capacity_bps : high_capacity_bps;
        const auto adaptive_video_bps = static_cast<std::int64_t>(adaptive.current_kbps()) * 1000;
        const unsigned adaptive_data_packets = std::max(1u, static_cast<unsigned>(
            (nominal_data_packets * adaptive_video_bps + requested_video_bps - 1) /
            requested_video_bps));
        const unsigned legacy_data_packets = std::max(1u, static_cast<unsigned>(
            (nominal_data_packets * legacy_video_bps + requested_video_bps - 1) /
            requested_video_bps));
        const auto adaptive_base = layout_for(adaptive_data_packets, base_percent, min_parity_packets);
        const auto legacy_layout = layout_for(legacy_data_packets, legacy_percent, min_parity_packets);
        if (!adaptive_base.valid || !legacy_layout.valid) continue;

        const auto old_estimated_bps = static_cast<std::int64_t>(legacy_data_packets) *
            packet_bytes * 8 * fps +
            static_cast<std::int64_t>(legacy_layout.total_parity) * packet_bytes * 8 * fps;
        const auto old_capacity_drop = legacy_queue_ms > 50 && old_estimated_bps > capacity
            ? static_cast<unsigned>(std::min<std::int64_t>(5000,
                (old_estimated_bps - capacity) * 10'000 / old_estimated_bps)) : 0u;
        const auto adaptive_estimated_bps = static_cast<std::int64_t>(adaptive_data_packets) *
            packet_bytes * 8 * fps +
            static_cast<std::int64_t>(adaptive_base.total_parity) * packet_bytes * 8 * fps +
            adaptive.fec_send_rate_bps();
        const auto adaptive_capacity_drop = adaptive_queue_ms > 50 && adaptive_estimated_bps > capacity
            ? static_cast<unsigned>(std::min<std::int64_t>(5000,
                (adaptive_estimated_bps - capacity) * 10'000 / adaptive_estimated_bps)) : 0u;

        std::uint64_t adaptive_data_lost = 0, adaptive_data_total = 0;
        std::uint64_t adaptive_sent_bytes = 0, adaptive_received_bytes = 0;
        std::uint64_t adaptive_base_bytes = 0;
        std::uint64_t legacy_parity_sent = 0;
        unsigned adaptive_failed = 0;
        const auto observed_at = start + std::chrono::milliseconds((window + 1) * 100);
        const auto decision_allowance = adaptive.fec_send_rate_bps();
        result.peak_extra_allowance_bps = std::max(result.peak_extra_allowance_bps, decision_allowance);

        for (unsigned frame_offset = 0; frame_offset < frames_per_window; ++frame_offset) {
            const auto frame = static_cast<std::uint64_t>(window) * frames_per_window + frame_offset;
            const auto old_layout = layout_for(legacy_data_packets, legacy_percent, min_parity_packets);
            const auto base_layout = layout_for(adaptive_data_packets, base_percent, min_parity_packets);
            if (!old_layout.valid || !base_layout.valid) continue;

            unsigned old_failed = 0;
            unsigned old_offset = 0;
            for (unsigned block = 0; block < old_layout.count; ++block) {
                unsigned block_data_lost = 0, block_parity_lost = 0;
                for (unsigned p = 0; p < old_layout.data[block]; ++p)
                    block_data_lost += data_lost(scenario, frame, old_offset + p,
                                                 random_threshold, old_capacity_drop);
                for (unsigned p = 0; p < old_layout.parity[block]; ++p)
                    block_parity_lost += parity_lost(scenario, frame, block, p, old_capacity_drop);
                old_failed += block_data_lost > old_layout.parity[block] -
                    std::min(old_layout.parity[block], block_parity_lost);
                old_offset += old_layout.data[block];
            }

            unsigned adaptive_frame_data_lost = 0;
            for (unsigned p = 0; p < adaptive_data_packets; ++p)
                adaptive_frame_data_lost += data_lost(scenario, frame, p, random_threshold,
                                                       adaptive_capacity_drop);
            adaptive_data_lost += adaptive_frame_data_lost;
            adaptive_data_total += adaptive_data_packets;

            extra_tokens_bits = std::min<std::int64_t>(extra_tokens_bits + decision_allowance / fps,
                                                       8 * packet_bytes * 8);
            const auto extra_allowance = static_cast<unsigned>(extra_tokens_bits / (packet_bytes * 8));
            const int adaptive_percent = adaptive.percentage(false, adaptive_data_packets,
                min_parity_packets, adaptive_data_packets * packet_bytes, packet_bytes, extra_allowance);
            const auto new_layout = layout_for(adaptive_data_packets,
                static_cast<unsigned>(std::max<int>(base_percent, adaptive_percent)), min_parity_packets);
            if (!new_layout.valid) continue;
            const auto extra_in_layout = new_layout.total_parity > base_layout.total_parity
                ? new_layout.total_parity - base_layout.total_parity : 0u;
            const auto sent_extra = std::min(extra_in_layout, extra_allowance);
            unsigned new_failed = 0;
            unsigned remaining_extra = sent_extra;
            unsigned new_offset = 0;
            for (unsigned block = 0; block < new_layout.count; ++block) {
                unsigned block_data_lost = 0, block_parity_received = 0;
                for (unsigned p = 0; p < new_layout.data[block]; ++p)
                    block_data_lost += data_lost(scenario, frame, new_offset + p,
                                                 random_threshold, adaptive_capacity_drop);
                const auto base_r = base_layout.parity[block];
                const auto selected_r = new_layout.parity[block];
                const auto extra_r = std::min(selected_r > base_r ? selected_r - base_r : 0u,
                                              remaining_extra);
                remaining_extra -= extra_r;
                for (unsigned p = 0; p < base_r + extra_r; ++p) {
                    if (!parity_lost(scenario, frame, block, p, adaptive_capacity_drop)) {
                        ++block_parity_received;
                        adaptive_received_bytes += packet_bytes;
                    }
                }
                new_failed += block_data_lost > block_parity_received;
                adaptive_base_bytes += static_cast<std::uint64_t>(base_r) * packet_bytes;
                new_offset += new_layout.data[block];
            }
            adaptive_failed += new_failed;
            result.legacy_failed_frames += old_failed != 0;
            result.adaptive_failed_frames += new_failed != 0;
            result.legacy_parity_packets += old_layout.total_parity;
            result.adaptive_parity_packets += base_layout.total_parity + sent_extra;
            legacy_parity_sent += old_layout.total_parity;
            extra_tokens_bits -= static_cast<std::int64_t>(sent_extra) * packet_bytes * 8;
            adaptive_sent_bytes += static_cast<std::uint64_t>(adaptive_data_packets) * packet_bytes +
                                   static_cast<std::uint64_t>(base_layout.total_parity + sent_extra) * packet_bytes;
            adaptive_received_bytes += static_cast<std::uint64_t>(adaptive_data_packets - adaptive_frame_data_lost) * packet_bytes;
        }

        const auto sent_bps = static_cast<std::int64_t>(adaptive_sent_bytes) * 8 * 10;
        const auto received_bps = static_cast<std::int64_t>(adaptive_received_bytes) * 8 * 10;
        adaptive_queue_ms = sent_bps > capacity
            ? std::min<std::int64_t>(2'000, adaptive_queue_ms + (sent_bps - capacity) * 100 / capacity)
            : std::max<std::int64_t>(0, adaptive_queue_ms - 100);
        const auto old_sent_bps = static_cast<std::int64_t>(legacy_data_packets) *
            packet_bytes * 8 * fps +
            static_cast<std::int64_t>(legacy_parity_sent) * packet_bytes * 8 * 10;
        legacy_queue_ms = old_sent_bps > capacity
            ? std::min<std::int64_t>(2'000, legacy_queue_ms + (old_sent_bps - capacity) * 100 / capacity)
            : std::max<std::int64_t>(0, legacy_queue_ms - 100);

        const auto actual_loss_bp = adaptive_data_total
            ? static_cast<unsigned>(adaptive_data_lost * 10'000 / adaptive_data_total) : target_loss_basis_points;
        const auto failed_bp = adaptive_failed * 10'000 / frames_per_window;
        result.data_lost += adaptive_data_lost;
        result.data_total += adaptive_data_total;
        result.min_adaptive_video_bps = std::min(result.min_adaptive_video_bps,
                                                  static_cast<std::int64_t>(adaptive.current_kbps()) * 1000);
        result.max_adaptive_queue_ms = std::max(result.max_adaptive_queue_ms, adaptive_queue_ms);

        oreach::VideoFecRate::Sample sample;
        sample.observed_at = observed_at;
        sample.sent_bps = sent_bps;
        sample.received_bps = received_bps;
        sample.video_sent_bps = static_cast<std::int64_t>(adaptive_data_total) * packet_bytes * 8 * 10;
        sample.base_fec_bps = static_cast<std::int64_t>(adaptive_base_bytes) * 8 * 10;
        sample.rtt_ms = 36 + adaptive_queue_ms;
        sample.queue_delay_ms = adaptive_queue_ms;
        sample.loss_basis_points = actual_loss_bp;
        sample.unrecovered_basis_points = failed_bp;
        sample.has_video = true;
        sample.valid_feedback = true;
        adaptive.update_path(sample, observed_at);
        adaptive.tune([](int kbps) { return kbps; }, observed_at);
        result.min_adaptive_video_bps = std::min(result.min_adaptive_video_bps,
                                                  static_cast<std::int64_t>(adaptive.current_kbps()) * 1000);

        legacy.sent(legacy_data_packets * frames_per_window);
        for (unsigned frame_offset = 0; frame_offset < frames_per_window; ++frame_offset) {
            const auto frame = static_cast<std::uint32_t>(window * frames_per_window + frame_offset);
            const auto k = legacy_data_packets;
            const auto r = legacy_layout.total_parity;
            unsigned data_lost_count = 0, parity_lost_count = 0;
            for (unsigned p = 0; p < k; ++p)
                data_lost_count += data_lost(scenario, frame, p, random_threshold, old_capacity_drop);
            for (unsigned p = 0; p < r; ++p)
                parity_lost_count += parity_lost(scenario, frame, 0, p, old_capacity_drop);
            legacy.report(frame, 0, k, r, k - std::min(k, data_lost_count),
                          r - std::min(r, parity_lost_count));
        }
        if ((window + 1) % 3 == 0) {
            legacy.ping(observed_at);
            legacy.tune([](int kbps) { return kbps; }, observed_at);
            legacy_percent = static_cast<unsigned>(legacy.percentage(false, legacy_data_packets));
            legacy_video_bps = legacy_percent >= 200
                ? requested_video_bps / 3
                : legacy_percent >= 80 ? requested_video_bps * 120 / 220 : requested_video_bps;
        }
    }
    return result;
}
} // namespace

int main() {
    constexpr std::array scenarios{
        Scenario{"seed-57 / burst-4", 57, 4},
        Scenario{"seed-211 / burst-8", 211, 8},
        Scenario{"seed-2027 / burst-16", 2027, 16},
    };
    std::cout << "Synthetic production-policy replay (model only; no network/decoder)\n"
              << "duration=300s fps=60 video target=10Mbps; capacity=30->12->30Mbps (120..240s)\n"
              << "nominal K=20, 1000B packets, base=20%, min parity=2, expected data loss=10.5%\n"
              << "nominal actual video=9.6Mbps is deliberately below 10Mbps encoder target\n"
              << "token bucket is an 8-packet model burst cap, not a measured Tailscale queue limit\n"
              << "legacy target derating is modelled; both use same base loss stream plus load-dependent queue drops\n"
              << "scenario,observed_data_loss_pct,legacy_unrecovered_frames,adaptive_unrecovered_frames,"
                 "legacy_parity_packets,adaptive_parity_packets,adaptive_video_target_min_bps,peak_extra_allowance_bps,max_model_queue_ms\n";
    for (const auto& scenario : scenarios) {
        const auto result = replay(scenario);
        const double loss_percent = result.data_total
            ? 100.0 * result.data_lost / result.data_total : 0.0;
        std::cout << scenario.name << ',' << std::fixed << std::setprecision(2) << loss_percent << ','
                  << result.legacy_failed_frames << ',' << result.adaptive_failed_frames << ','
                  << result.legacy_parity_packets << ',' << result.adaptive_parity_packets << ','
                  << result.min_adaptive_video_bps << ',' << result.peak_extra_allowance_bps << ','
                  << result.max_adaptive_queue_ms << '\n';
    }
    return 0;
}
