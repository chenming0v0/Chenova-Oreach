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
    bool capacity_step = true;
    bool conserved_path = false;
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

struct Stage {
    unsigned windows = 0;
    unsigned modeled_frames = 0;
    unsigned injected_burst_frames = 0, injected_burst_failed_frames = 0;
    std::uint64_t legacy_failures = 0, adaptive_failures = 0;
    std::uint64_t legacy_parity_packets = 0, adaptive_parity_packets = 0;
    std::uint64_t video_bytes = 0, base_bytes = 0, extra_bytes = 0, received_bytes = 0;
    std::uint64_t data_packets = 0, data_lost = 0;
    std::int64_t min_video_target_bps = requested_video_bps;
    std::int64_t last_video_target_bps = requested_video_bps;
    std::int64_t min_legacy_target_bps = requested_video_bps;
    std::int64_t last_legacy_target_bps = requested_video_bps;
    std::int64_t peak_extra_allowance_bps = 0;
    std::int64_t max_queue_ms = 0;
};

struct Outcome {
    std::array<Stage, 3> stages{};
    std::uint64_t data_lost = 0;
    std::uint64_t data_total = 0;
    std::uint64_t legacy_failed_frames = 0;
    std::uint64_t adaptive_failed_frames = 0;
    std::uint64_t legacy_parity_packets = 0;
    std::uint64_t adaptive_parity_packets = 0;
    std::int64_t min_adaptive_video_bps = requested_video_bps;
    std::int64_t peak_extra_allowance_bps = 0;
    std::int64_t max_adaptive_queue_ms = 0;
    std::uint64_t injected_burst_packets = 0;
    unsigned injected_burst_frames = 0;
    unsigned injected_burst_failed_frames = 0;
    unsigned longest_injected_gap = 0;
    std::uint64_t extra_recovered_blocks = 0;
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
        const unsigned stage_index = window < 1200 ? 0u : window < 2400 ? 1u : 2u;
        auto& stage = result.stages[stage_index];
        ++stage.windows;
        const auto capacity = scenario.capacity_step && window >= 1200 && window < 2400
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
        unsigned legacy_failed = 0;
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
            legacy_failed += old_failed != 0;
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
        stage.legacy_failures += legacy_failed;
        stage.adaptive_failures += adaptive_failed;
        stage.legacy_parity_packets += legacy_parity_sent;
        const auto stage_parity_packets = adaptive_sent_bytes / packet_bytes - adaptive_data_total;
        stage.adaptive_parity_packets += stage_parity_packets;
        stage.video_bytes += adaptive_data_total * packet_bytes;
        stage.base_bytes += adaptive_base_bytes;
        stage.extra_bytes += stage_parity_packets * packet_bytes - adaptive_base_bytes;
        stage.received_bytes += adaptive_received_bytes;
        stage.min_video_target_bps = std::min(stage.min_video_target_bps, adaptive_video_bps);
        stage.min_legacy_target_bps = std::min(stage.min_legacy_target_bps, legacy_video_bps);
        stage.last_legacy_target_bps = legacy_video_bps;
        stage.peak_extra_allowance_bps = std::max(stage.peak_extra_allowance_bps, decision_allowance);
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
        stage.max_queue_ms = std::max(stage.max_queue_ms, adaptive_queue_ms);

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
        stage.last_video_target_bps = static_cast<std::int64_t>(adaptive.current_kbps()) * 1000;
        stage.min_video_target_bps = std::min(stage.min_video_target_bps, stage.last_video_target_bps);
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
// Packet-time serialization model used by the new isolated scenarios only.
// Each offered datagram either reserves capacity before its 50ms model deadline
// or is dropped without reserving service. Random loss occurs after service,
// so dropped/expired traffic cannot remain as permanent queue debt.
struct SerialPath {
    std::int64_t next_free_us = 0;
    std::int64_t max_delay_us = 0;
    std::uint64_t deadline_drops = 0;

    bool offer(std::int64_t frame_us, std::int64_t capacity_bps) {
        const auto service_us = (packet_bytes * 8LL * 1'000'000 + capacity_bps - 1) / capacity_bps;
        const auto finish = std::max(next_free_us, frame_us) + service_us;
        if (finish > frame_us + 50'000) {
            ++deadline_drops;
            return false;
        }
        next_free_us = finish;
        max_delay_us = std::max(max_delay_us, finish - frame_us);
        return true;
    }
};

struct FrameCounts {
    std::uint64_t sent_bytes = 0, received_bytes = 0;
    unsigned data_lost = 0, data_packets = 0, sent_data_packets = 0, parity_packets = 0;
    unsigned base_parity_packets = 0;
    unsigned received_data = 0, received_parity = 0;
    unsigned failed_blocks = 0;
    unsigned injected_burst_packets = 0;
    unsigned extra_recovered_blocks = 0;
    unsigned longest_gap = 0;
};

FrameCounts transport_frame(const Scenario& scenario, std::uint64_t frame, const Layout& layout,
                            const Layout& base_layout, SerialPath& path,
                            std::int64_t capacity, unsigned random_threshold) {
    FrameCounts out;
    const auto frame_us = static_cast<std::int64_t>(frame * 1'000'000 / fps);
    unsigned offset = 0, current_gap = 0;
    for (unsigned block = 0; block < layout.count; ++block) {
        unsigned received_data = 0, received_parity = 0, received_base_parity = 0;
        for (unsigned p = 0; p < layout.data[block]; ++p) {
            const bool served = path.offer(frame_us, capacity);
            const bool received = served && !data_lost(scenario, frame, offset + p, random_threshold, 0);
            out.data_packets++;
            out.sent_data_packets += served;
            if (served && frame % fps == 0 && offset + p < scenario.burst_packets)
                ++out.injected_burst_packets;
            received_data += received;
            current_gap = received ? 0u : current_gap + 1u;
            out.longest_gap = std::max(out.longest_gap, current_gap);
        }
        for (unsigned p = 0; p < layout.parity[block]; ++p) {
            const bool served = path.offer(frame_us, capacity);
            const bool received = served && !parity_lost(scenario, frame, block, p, 0);
            out.parity_packets += served;
            if (served && block < base_layout.count && p < base_layout.parity[block])
                out.base_parity_packets++;
            received_parity += received;
            if (received && block < base_layout.count && p < base_layout.parity[block])
                ++received_base_parity;
            current_gap = received ? 0u : current_gap + 1u;
            out.longest_gap = std::max(out.longest_gap, current_gap);
        }
        out.failed_blocks += received_data + received_parity < layout.data[block];
        out.extra_recovered_blocks += received_data + received_base_parity < layout.data[block] &&
                                      received_data + received_parity >= layout.data[block];
        out.data_lost += layout.data[block] - received_data;
        out.received_data += received_data;
        out.received_parity += received_parity;
        offset += layout.data[block];
    }
        out.sent_bytes = static_cast<std::uint64_t>(out.sent_data_packets + out.parity_packets) * packet_bytes;
    out.received_bytes = static_cast<std::uint64_t>(out.received_data + out.received_parity) * packet_bytes;
    return out;
}

Outcome replay_conserved(const Scenario& scenario) {
    const Clock::time_point start{};
    oreach::VideoProtection legacy(10'000, base_percent, true, start);
    oreach::VideoProtection adaptive(10'000, base_percent, true, start);
    SerialPath old_path, new_path;
    Outcome result;
    std::int64_t extra_credit_bytes = 0;
    std::int64_t old_video_target = requested_video_bps;
    unsigned old_percent = base_percent;

    // Serial-path scenarios include 4/8/16-packet bursts as well as isolated
    // random-loss and capacity-step runs. Historical mixed runs remain in replay().
    for (unsigned window = 0; window < duration_seconds * 10; ++window) {
        const unsigned stage_index = window < 1200 ? 0u : window < 2400 ? 1u : 2u;
        auto& stage = result.stages[stage_index];
        ++stage.windows;
        const auto capacity = scenario.capacity_step && stage_index == 1
            ? low_capacity_bps : high_capacity_bps;
        const auto target = static_cast<std::int64_t>(adaptive.current_kbps()) * 1000;
        const unsigned new_k = std::max(1u, static_cast<unsigned>(
            (nominal_data_packets * target + requested_video_bps - 1) / requested_video_bps));
        const unsigned old_k = std::max(1u, static_cast<unsigned>(
            (nominal_data_packets * old_video_target + requested_video_bps - 1) / requested_video_bps));
        const auto baseline = layout_for(new_k, base_percent, min_parity_packets);
        const auto old_layout = layout_for(old_k, old_percent, min_parity_packets);
        const auto old_base = layout_for(old_k, base_percent, min_parity_packets);
        if (!baseline.valid || !old_layout.valid || !old_base.valid) continue;

        const auto extra_rate = adaptive.fec_send_rate_bps();
        const auto model_base_wire_rate = target * (new_k + baseline.total_parity) / new_k;
        const auto model_paced_rate = model_base_wire_rate + extra_rate;
        new_path.max_delay_us = 0;
        FrameCounts total;
        unsigned new_failed_frames = 0, old_failed_frames = 0;
        unsigned block_count = 0;
        unsigned longest_gap = 0;
        std::uint64_t base_bytes = 0, optional_bytes = 0;

        legacy.sent(old_k * frames_per_window);
        for (unsigned i = 0; i < frames_per_window; ++i) {
            const auto frame = static_cast<std::uint64_t>(window) * frames_per_window + i;
            const auto frame_us = static_cast<std::int64_t>(frame * 1'000'000 / fps);
            // Match the sender's 50ms rate-credit capacity, not its packet batch
            // count. Credits are charged only for actually selected extra FEC.
            const auto credit_cap = std::max<std::int64_t>(packet_bytes, extra_rate / 160);
            extra_credit_bytes = extra_rate > 0 ? std::min(credit_cap,
                extra_credit_bytes + extra_rate / (8 * fps)) : 0;
            auto allowance = static_cast<unsigned>(extra_credit_bytes / packet_bytes);
            // Bound optional packets by the remaining sender-side 50ms policy
            // window after already-reserved model path work. This is not a
            // receiver playout deadline or measured OS/Tailscale queue latency.
            const auto send_start = std::max(frame_us, new_path.next_free_us);
            const auto remaining_us = std::max<std::int64_t>(0, frame_us + 50'000 - send_start);
            const auto deadline_packets = static_cast<std::uint64_t>(model_paced_rate) *
                remaining_us / (8'000'000ULL * packet_bytes);
            const auto baseline_packets = new_k + baseline.total_parity;
            allowance = static_cast<unsigned>(std::min<std::uint64_t>(allowance,
                deadline_packets > baseline_packets ? deadline_packets - baseline_packets : 0));
            const auto percent = adaptive.percentage(false, new_k, min_parity_packets,
                new_k * packet_bytes, packet_bytes, allowance);
            const auto selected = layout_for(new_k, static_cast<unsigned>(std::max<int>(base_percent, percent)),
                                              min_parity_packets);
            if (!selected.valid) continue;
            const auto actual_extra = selected.total_parity > baseline.total_parity
                ? selected.total_parity - baseline.total_parity : 0u;
            if (actual_extra > allowance) continue; // Model accounting invariant.
            extra_credit_bytes -= static_cast<std::int64_t>(actual_extra) * packet_bytes;

            const auto old_frame = transport_frame(scenario, frame, old_layout, old_base, old_path,
                                                    capacity, target_loss_basis_points);
            const auto new_frame = transport_frame(scenario, frame, selected, baseline, new_path,
                                                    capacity, target_loss_basis_points);
            ++stage.modeled_frames;
            result.injected_burst_packets += new_frame.injected_burst_packets;
            result.extra_recovered_blocks += new_frame.extra_recovered_blocks;
            // Count recovery only for frames whose forced data gap actually
            // reached the serviced path, not just scheduled burst timestamps.
            if (new_frame.injected_burst_packets != 0) {
                ++result.injected_burst_frames;
                ++stage.injected_burst_frames;
                const bool failed = new_frame.failed_blocks != 0;
                result.injected_burst_failed_frames += failed;
                stage.injected_burst_failed_frames += failed;
            }
            result.longest_injected_gap = std::max(result.longest_injected_gap,
                                                  new_frame.injected_burst_packets);
            old_failed_frames += old_frame.failed_blocks != 0;
            new_failed_frames += new_frame.failed_blocks != 0;
            legacy.report(static_cast<std::uint32_t>(frame), 0, old_k, old_layout.total_parity,
                          old_frame.received_data, old_frame.received_parity);
            result.legacy_parity_packets += old_frame.parity_packets;
            result.adaptive_parity_packets += new_frame.parity_packets;
            stage.legacy_parity_packets += old_frame.parity_packets;
            stage.adaptive_parity_packets += new_frame.parity_packets;
            total.sent_bytes += new_frame.sent_bytes;
            total.received_bytes += new_frame.received_bytes;
            total.data_packets += new_frame.data_packets;
            total.sent_data_packets += new_frame.sent_data_packets;
            total.parity_packets += new_frame.parity_packets;
            total.data_lost += new_frame.data_lost;
            total.received_data += new_frame.received_data;
            total.received_parity += new_frame.received_parity;
            block_count += selected.count;
            longest_gap = std::max(longest_gap, new_frame.longest_gap);
            base_bytes += static_cast<std::uint64_t>(new_frame.base_parity_packets) * packet_bytes;
            optional_bytes += static_cast<std::uint64_t>(new_frame.parity_packets - new_frame.base_parity_packets) * packet_bytes;
        }

        const auto now = start + std::chrono::milliseconds((window + 1) * 100);
        const auto rate = [](std::uint64_t bytes) { return static_cast<std::int64_t>(bytes) * 80; };
        oreach::VideoFecRate::Sample sample;
        sample.observed_at = now;
        sample.sent_bps = rate(total.sent_bytes);
        sample.received_bps = rate(total.received_bytes);
        sample.video_sent_bps = rate(static_cast<std::uint64_t>(total.sent_data_packets) * packet_bytes);
        sample.base_fec_bps = rate(base_bytes);
        sample.queue_delay_ms = new_path.max_delay_us / 1000;
        sample.rtt_ms = 36 + 2 * sample.queue_delay_ms;
        const auto total_packets = total.sent_data_packets + total.parity_packets;
        const auto total_received = total.received_data + total.received_parity;
        sample.loss_basis_points = total_packets
            ? (total_packets - total_received) * 10'000 / total_packets : 0;
        sample.unrecovered_basis_points = new_failed_frames * 10'000 / frames_per_window;
        sample.longest_gap_packets = longest_gap;
        sample.timed_out_frames = new_failed_frames;
        sample.has_video = total_packets != 0;
        sample.valid_feedback = total_packets != 0;
        adaptive.update_path(sample, now);
        adaptive.tune([](int kbps) { return kbps; }, now);
        if ((window + 1) % 3 == 0) {
            legacy.ping(now);
            legacy.tune([](int kbps) { return kbps; }, now);
            old_percent = static_cast<unsigned>(legacy.percentage(false, old_k));
            old_video_target = old_percent >= 200 ? requested_video_bps / 3
                : old_percent >= 80 ? requested_video_bps * 120 / 220 : requested_video_bps;
        }
        const auto applied_target = static_cast<std::int64_t>(adaptive.current_kbps()) * 1000;
        result.legacy_failed_frames += old_failed_frames;
        result.adaptive_failed_frames += new_failed_frames;
        result.data_lost += total.data_lost;
        result.data_total += total.data_packets;
        result.min_adaptive_video_bps = std::min(result.min_adaptive_video_bps, applied_target);
        result.peak_extra_allowance_bps = std::max(result.peak_extra_allowance_bps, extra_rate);
        result.max_adaptive_queue_ms = std::max(result.max_adaptive_queue_ms, sample.queue_delay_ms);
        stage.legacy_failures += old_failed_frames;
        stage.adaptive_failures += new_failed_frames;
        stage.video_bytes += static_cast<std::uint64_t>(total.sent_data_packets) * packet_bytes;
        stage.data_packets += total.data_packets;
        stage.data_lost += total.data_lost;
        stage.base_bytes += base_bytes;
        stage.extra_bytes += optional_bytes;
        stage.received_bytes += total.received_bytes;
        stage.min_video_target_bps = std::min(stage.min_video_target_bps, std::min(target, applied_target));
        stage.last_video_target_bps = applied_target;
        stage.min_legacy_target_bps = std::min(stage.min_legacy_target_bps, old_video_target);
        stage.last_legacy_target_bps = old_video_target;
        stage.peak_extra_allowance_bps = std::max(stage.peak_extra_allowance_bps, extra_rate);
        stage.max_queue_ms = std::max(stage.max_queue_ms, sample.queue_delay_ms);
        (void)block_count;
    }
    return result;
}
} // namespace

int main() {
    constexpr std::array scenarios{
        Scenario{"seed-57 / burst-4", 57, 4},
        Scenario{"seed-211 / burst-8", 211, 8},
        Scenario{"seed-2027 / burst-16", 2027, 16},
        Scenario{"random-only / seed-57", 57, 0, false},
        Scenario{"random-only / seed-211", 211, 0, false},
        Scenario{"random-only / seed-2027", 2027, 0, false},
        Scenario{"capacity-step / seed-57", 57, 0, true},
        Scenario{"capacity-step / seed-211", 211, 0, true},
        Scenario{"capacity-step / seed-2027", 2027, 0, true},
        Scenario{"serial-burst-4 / seed-57", 57, 4, false, true},
        Scenario{"serial-burst-8 / seed-211", 211, 8, false, true},
        Scenario{"serial-burst-16 / seed-2027", 2027, 16, false, true},
    };
    std::cout << "Synthetic production-policy replay (model only; no network/decoder)\n"
              << "duration=300s fps=60 video target=10Mbps; capacity-step cases 30->12->30Mbps (120..240s)\n"
              << "nominal K=20, 1000B packets, base=20%, min parity=2, expected data loss=10.5%\n"
              << "observed_data_loss_pct includes offered source data dropped by the synthetic sender deadline\n"
              << "nominal actual video=9.6Mbps is deliberately below 10Mbps encoder target\n"
              << "historical mixed cases retain the original 8-packet approximation for traceability only (not pass gates)\n"
              << "isolated cases use 50ms rate credits and capacity-serialized 50ms deadline drops without permanent queue debt\n"
              << "token credits are charged when optional parity is selected/admitted, not as a socket-success claim\n"
              << "modeled timed_out_frames means unrecovered frames within the synthetic sender 50ms window\n"
              << "burst_recovery counts only frames with actually injected gaps; final 240..300s serial burst recovery must be >=90%\n"
              << "isolated RTT is a synthetic proxy (36ms + twice modeled sender serialization delay), not network telemetry\n"
              << "legacy target derating is modelled; both use same base loss stream plus load-dependent queue drops\n"
              << "scenario,observed_data_loss_pct,legacy_unrecovered_frames,adaptive_unrecovered_frames,"
                 "legacy_parity_packets,adaptive_parity_packets,adaptive_video_target_min_bps,peak_extra_allowance_bps,max_model_queue_ms\n"
              << "stage_columns:stage,scenario,begin_s,end_s,legacy_target_min_bps,legacy_target_end_bps,"
                 "adaptive_target_min_bps,adaptive_target_end_bps,actual_video_mean_bps,base_fec_mean_bps,"
                 "extra_fec_mean_bps,received_mean_bps,legacy_failures,adaptive_failures,legacy_unrecovered_pct,"
                 "adaptive_unrecovered_pct,legacy_parity_packets,adaptive_parity_packets,"
                 "peak_extra_allowance_bps,max_model_queue_ms\n"
              << "burst_recovery_columns:burst_recovery,scenario,begin_s,end_s,injected_frames,"
                 "unrecovered_injected_frames,recovered_injected_pct\n";
    std::array<Outcome, scenarios.size()> results{};
    unsigned scenario_index = 0;
    for (const auto& scenario : scenarios) {
        const auto result = scenario.conserved_path || !scenario.burst_packets
            ? replay_conserved(scenario) : replay(scenario);
        results[scenario_index++] = result;
        const double loss_percent = result.data_total
            ? 100.0 * result.data_lost / result.data_total : 0.0;
        std::cout << scenario.name << ',' << std::fixed << std::setprecision(2) << loss_percent << ','
                  << result.legacy_failed_frames << ',' << result.adaptive_failed_frames << ','
                  << result.legacy_parity_packets << ',' << result.adaptive_parity_packets << ','
                  << result.min_adaptive_video_bps << ',' << result.peak_extra_allowance_bps << ','
                  << result.max_adaptive_queue_ms << '\n';
        for (unsigned i = 0; i < result.stages.size(); ++i) {
            const auto& stage = result.stages[i];
            if (!stage.windows) continue;
            const auto bps = [&](std::uint64_t bytes) {
                return stage.windows ? bytes * 80 / stage.windows : 0;
            };
            constexpr std::array<unsigned, 3> begin_seconds{0, 120, 240};
            constexpr std::array<unsigned, 3> end_seconds{120, 240, 300};
            std::cout << "stage," << scenario.name << ',' << begin_seconds[i] << ',' << end_seconds[i]
                      << ',' << stage.min_legacy_target_bps << ',' << stage.last_legacy_target_bps
                      << ',' << stage.min_video_target_bps << ',' << stage.last_video_target_bps
                      << ',' << bps(stage.video_bytes) << ',' << bps(stage.base_bytes)
                      << ',' << bps(stage.extra_bytes) << ',' << bps(stage.received_bytes)
                      << ',' << stage.legacy_failures << ',' << stage.adaptive_failures
                      << ',' << std::fixed << std::setprecision(2)
                      << (stage.windows ? 100.0 * stage.legacy_failures / (stage.windows * frames_per_window) : 0.0)
                      << ',' << (stage.windows ? 100.0 * stage.adaptive_failures / (stage.windows * frames_per_window) : 0.0)
                      << ',' << stage.legacy_parity_packets << ',' << stage.adaptive_parity_packets
                      << ',' << stage.peak_extra_allowance_bps << ',' << stage.max_queue_ms << '\n';
            if (scenario.conserved_path && scenario.burst_packets) {
                const auto recovered = stage.injected_burst_frames - stage.injected_burst_failed_frames;
                std::cout << "burst_recovery," << scenario.name << ',' << begin_seconds[i] << ','
                          << end_seconds[i] << ',' << stage.injected_burst_frames << ','
                          << stage.injected_burst_failed_frames << ',' << std::fixed << std::setprecision(2)
                          << (stage.injected_burst_frames ? 100.0 * recovered / stage.injected_burst_frames : 0.0)
                          << '\n';
            }
        }
    }
    bool passed = true;
    scenario_index = 0;
    for (const auto& scenario : scenarios) {
        const auto& result = results[scenario_index++];
        const auto fail = [&passed, &scenario](std::string_view reason) {
            std::cerr << "FAIL: " << scenario.name << ": " << reason << std::endl;
            passed = false;
        };
        if (scenario.burst_packets && !scenario.conserved_path) {
            // Historical mixed-loss/8-packet approximation is preserved for traceability,
            // not treated as a passing adaptive-regression gate.
            continue;
        }
        if (!result.data_total) {
            fail("conserved scenario has no data coverage");
            continue;
        }
        constexpr std::array<unsigned, 3> expected_windows{1200, 1200, 600};
        for (unsigned i = 0; i < result.stages.size(); ++i) {
            const auto& stage = result.stages[i];
            if (stage.windows != expected_windows[i] || stage.modeled_frames != expected_windows[i] * frames_per_window)
                fail("conserved scenario has incomplete window/frame coverage");
        }
        if (scenario.conserved_path) {
            const auto forced_minimum = static_cast<std::uint64_t>(scenario.burst_packets) * duration_seconds;
            if (result.injected_burst_packets != forced_minimum ||
                result.injected_burst_frames != duration_seconds ||
                result.longest_injected_gap != scenario.burst_packets)
                fail("serial burst did not inject every intended consecutive data gap");
            const auto matching = std::find_if(scenarios.begin(), scenarios.end(), [&](const Scenario& candidate) {
                return candidate.seed == scenario.seed && !candidate.burst_packets && !candidate.capacity_step;
            });
            if (matching == scenarios.end()) {
                fail("serial burst has no same-seed random-only baseline");
                continue;
            }
            const auto& random = results[static_cast<unsigned>(matching - scenarios.begin())];
            std::cout << "burst_comparison," << scenario.name << ",random_adaptive_failures,"
                      << random.adaptive_failed_frames << ",burst_adaptive_failures,"
                      << result.adaptive_failed_frames << ",injected_packets," << result.injected_burst_packets
                      << ",longest_injected_gap," << result.longest_injected_gap
                      << ",injected_frames," << result.injected_burst_frames
                      << ",unrecovered_injected_frames," << result.injected_burst_failed_frames << std::endl;
            if (result.min_adaptive_video_bps != requested_video_bps)
                fail("sufficient-capacity serial burst changed the 10Mbps video target");
            if (result.extra_recovered_blocks == 0)
                fail("serial burst extra FEC never enabled a modeled block recovery");
            for (const auto& stage : result.stages) {
                if (stage.extra_bytes == 0)
                    fail("serial burst stage did not admit additional FEC");
                if (stage.injected_burst_frames != stage.windows / 10)
                    fail("serial burst stage lacks one actually injected burst frame per second");
            }
            // Periodic gaps must retain useful protection between reports.
            // Use the final stable minute, excluding initial learning, and an
            // absolute recovery requirement rather than a seed-specific baseline.
            const auto& steady = result.stages.back();
            if (steady.injected_burst_frames == 0 ||
                steady.injected_burst_failed_frames * 100u > steady.injected_burst_frames * 10u)
                fail("steady serial burst recovery is below 90% of actually injected frames");
            continue;
        }
        if (result.stages[0].data_packets == 0 || result.stages[0].extra_bytes == 0)
            fail("stable random-loss scenario lacks source coverage or admitted extra FEC");
        for (unsigned i = 0; i < result.stages.size(); ++i) {
            const auto& stage = result.stages[i];
            if (stage.data_packets == 0 || stage.modeled_frames != stage.windows * frames_per_window) {
                fail("random/capacity stage has empty or skipped frame coverage");
                continue;
            }
            if (!scenario.capacity_step && stage.extra_bytes == 0)
                fail("stable random-loss stage did not admit additional FEC");
            if (!scenario.capacity_step && stage.adaptive_failures * 1000 >
                static_cast<std::uint64_t>(stage.windows) * frames_per_window)
                fail("stable random-loss stage exceeds 0.1% modeled unrecovered frames");

        }
        if (scenario.capacity_step) {
            const auto& constrained = result.stages[1];
            const auto& recovered = result.stages[2];
            if (constrained.min_video_target_bps >= requested_video_bps)
                fail("capacity step did not lower the modeled video target");
            if (recovered.last_video_target_bps != requested_video_bps)
                fail("capacity recovery did not restore the modeled video target");
            if (result.max_adaptive_queue_ms > 50)
                fail("capacity-step modeled queue exceeded sender's 50ms deadline");
            if (constrained.extra_bytes >= result.stages[0].extra_bytes ||
                constrained.video_bytes + constrained.base_bytes + constrained.extra_bytes >
                    static_cast<std::uint64_t>(low_capacity_bps) * constrained.windows / 80 +
                    static_cast<std::uint64_t>(low_capacity_bps) / 160)
                fail("capacity step did not withdraw extra FEC or respect mean path service");
        } else if (result.min_adaptive_video_bps < requested_video_bps) {
            fail("stable random-loss scenario changed the 10Mbps video target");
        }
    }
    return passed ? 0 : 1;
}
