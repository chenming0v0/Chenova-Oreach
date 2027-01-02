// SPDX-License-Identifier: GPL-3.0-only
#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <limits>

namespace oreach {

// Packet-count helpers for the existing four-block Reed-Solomon frame format.
// loss_basis_points is 0..10000 (e.g. 1050 means 10.50%).
class VideoFecBlocks {
public:
    struct FrameBlocks {
        std::array<unsigned, 4> data_packets{};
        unsigned count = 0;

        bool valid() const { return count != 0; }
    };

    struct FramePlan {
        FrameBlocks blocks{};
        unsigned percentage = 0;
        bool target_met = false;

        bool valid() const { return blocks.valid(); }
    };

    static constexpr unsigned max_blocks = 4;
    static constexpr unsigned max_shards_per_block = 255;
    static constexpr unsigned ordinary_failure_ppm = 1000;
    static constexpr unsigned key_frame_failure_ppm = 100;

    // Price a frame's complete data/base-FEC datagrams against pure encoded
    // bytes, not the rounded shard capacity (nor the short frame header).
    // Optional parity is a separate allowance. The ceiling only keeps the
    // sender's subsequent rate * 50ms int64 calculation representable.
    static constexpr std::int64_t max_pacing_rate_bps =
        (std::numeric_limits<std::int64_t>::max)() / 50'000'000;

    static std::int64_t pacing_rate_bps(std::int64_t video_bps, std::size_t encoded_bytes,
                                        std::size_t base_wire_bytes, std::int64_t extra_bps = 0) {
        const auto video = static_cast<std::uint64_t>(std::max<std::int64_t>(1, video_bps));
        const auto encoded = std::max<std::size_t>(1, encoded_bytes);
        const auto wire = std::max<std::size_t>(1, base_wire_bytes);
        std::int64_t base;
        if (video <= (std::numeric_limits<std::uint64_t>::max)() / wire) {
            base = static_cast<std::int64_t>(std::min<std::uint64_t>(
                max_pacing_rate_bps, video * wire / encoded));
        } else {
            // Only extreme caller inputs need a wider intermediate; ordinary
            // frame geometry takes the exact integer path above.
            const auto rate = static_cast<long double>(video) * wire / encoded;
            base = rate >= max_pacing_rate_bps ? max_pacing_rate_bps : static_cast<std::int64_t>(rate);
        }
        base = std::max<std::int64_t>(1, base);
        return base + std::clamp<std::int64_t>(extra_bps, 0, max_pacing_rate_bps - base);
    }

    // Packet-count convenience for a zero-percent layout. Earlier blocks are
    // rounded up to a whole shard; the final block receives the remainder.
    static FrameBlocks frame_blocks(unsigned data_packets) {
        FrameBlocks result;
        if (data_packets == 0 || data_packets > max_blocks * max_shards_per_block) return result;
        result.count = (data_packets + max_shards_per_block - 1) / max_shards_per_block;
        const unsigned each = (data_packets + result.count - 1) / result.count;
        for (unsigned i = 0; i + 1 < result.count; ++i) result.data_packets[i] = each;
        result.data_packets[result.count - 1] = data_packets - each * (result.count - 1);
        return result;
    }

    // Exact Sunshine-style byte layout for a candidate percentage. Returns an
    // invalid block list if the percentage requires more than four blocks or
    // a block would exceed the 255 total-shard limit.
    static FrameBlocks frame_blocks(std::size_t payload_bytes, std::size_t blocksize,
                                    unsigned percentage, unsigned minimum_parity_packets = 0) {
        FrameBlocks result;
        if (payload_bytes == 0 || blocksize == 0 || percentage > 240) return result;
        const unsigned max_data = percentage == 0 ? max_shards_per_block : std::min(
            25500u / (100u + percentage),
            minimum_parity_packets < max_shards_per_block ? max_shards_per_block - minimum_parity_packets : 0u);
        if (max_data == 0 || max_data > max_shards_per_block) return result;
        const std::size_t max_bytes = static_cast<std::size_t>(max_data) * blocksize;
        const std::size_t count = payload_bytes / max_bytes + (payload_bytes % max_bytes != 0);
        if (count == 0 || count > max_blocks) return result;
        const std::size_t unaligned = payload_bytes / count;
        const std::size_t aligned = (unaligned / blocksize + (unaligned % blocksize != 0)) * blocksize;
        result.count = static_cast<unsigned>(count);
        for (unsigned i = 0; i + 1 < result.count; ++i) {
            result.data_packets[i] = static_cast<unsigned>(aligned / blocksize);
        }
        const std::size_t last_bytes = payload_bytes - (count - 1) * aligned;
        result.data_packets[result.count - 1] = static_cast<unsigned>(last_bytes / blocksize + (last_bytes % blocksize != 0));
        for (unsigned i = 0; i < result.count; ++i) {
            if (result.data_packets[i] == 0 || result.data_packets[i] +
                (percentage == 0 ? 0u : std::max(minimum_parity_packets,
                    (result.data_packets[i] * percentage + 99u) / 100u)) > max_shards_per_block) return {};
        }
        return result;
    }

    // Find the smallest parity count R for which a certain burst B plus
    // independent losses on K+R-B remaining shards meets the failure target.
    // With B=0 this is P[Binomial(K+R,p) > R]. Probability is evaluated in
    // log space; binary search avoids the much costlier R-by-R candidate scan.
    // If no legal R can meet the target, return the largest representable R.
    static unsigned required_parity(unsigned data_packets, unsigned loss_basis_points, bool key_frame,
                                    unsigned burst_packets = 0) {
        if (data_packets == 0 || data_packets > max_shards_per_block) return 0;
        return required_info(data_packets, std::min(loss_basis_points, 10000u), key_frame,
                             std::min(burst_packets, max_shards_per_block)).parity;
    }

    // Convert an exact block R/K ratio to the smallest whole-percent field that
    // can represent R parity packets when possible. Preserve a legal base and
    // never produce a percentage that would exceed 255 total shards.
    static unsigned percentage_for(unsigned data_packets, unsigned parity_packets, unsigned base_percent = 0) {
        if (data_packets == 0 || data_packets > max_shards_per_block) return 0;
        const unsigned max_parity = max_shards_per_block - data_packets;
        const unsigned parity = std::min(parity_packets, max_parity);
        const unsigned max_percent = (max_parity * 100u) / data_packets;
        const unsigned wanted = parity == 0 ? 0u : ((parity - 1) * 100u) / data_packets + 1u;
        return std::min(max_percent, std::max(std::min(base_percent, max_percent), wanted));
    }

    // Select a whole-frame percentage against the actual percentage-dependent
    // block layout and min-parity rule. Rates/extra-send budgets remain the
    // caller's responsibility. minimum_recovery_parity is an additional
    // measured-burst erasure budget for every block. The remaining shards must
    // still meet the random-loss target; taking max(random parity, burst) would
    // leave no margin for lost parity or additional data loss during a burst.
    // It does not alter p or the wire layout's negotiated minimum. If unreachable,
    // return the highest legal percentage with target_met=false.
    static FramePlan frame_plan(std::size_t payload_bytes, std::size_t blocksize,
                                unsigned loss_basis_points, bool key_frame,
                                unsigned base_percent, unsigned minimum_parity_packets = 0,
                                unsigned minimum_recovery_parity = 0) {
        FramePlan best;
        if (payload_bytes == 0 || blocksize == 0) return best;
        const unsigned limit = key_frame ? 240u : 200u;
        unsigned start = std::min(base_percent, limit);
        auto layout = frame_blocks(payload_bytes, blocksize, start, minimum_parity_packets);
        while (!layout.valid() && start > 0) layout = frame_blocks(payload_bytes, blocksize, --start, minimum_parity_packets);
        if (!layout.valid()) return best;

        for (unsigned percentage = start; percentage <= limit; ++percentage) {
            const auto blocks = frame_blocks(payload_bytes, blocksize, percentage, minimum_parity_packets);
            if (!blocks.valid()) break;
            bool met = true;
            for (unsigned i = 0; i < blocks.count; ++i) {
                const unsigned k = blocks.data_packets[i];
                const unsigned max_parity = max_shards_per_block - k;
                const unsigned parity = percentage == 0 ? 0u : std::min(max_parity, std::max(
                    minimum_parity_packets, (k * percentage + 99u) / 100u));
                const auto required = required_info(k, std::min(loss_basis_points, 10000u), key_frame,
                    std::min(minimum_recovery_parity, max_shards_per_block));
                if (parity < required.parity || !required.possible) met = false;
            }
            best = {blocks, percentage, met};
            if (met) return best;
        }
        return best;
    }

private:
    struct RequiredInfo { unsigned parity = 0; bool possible = false; };
    struct CacheEntry { unsigned loss = 0, burst = 0; RequiredInfo result{}; bool valid = false; };

    static RequiredInfo required_info(unsigned data_packets, unsigned loss, bool key_frame,
                                      unsigned burst_packets = 0) {
        static thread_local std::array<CacheEntry, 512> cache{};
        auto &entry = cache[data_packets * 2 + (key_frame ? 1u : 0u)];
        if (entry.valid && entry.loss == loss && entry.burst == burst_packets) return entry.result;
        RequiredInfo result;
        result.parity = calculate_parity(data_packets, loss, key_frame, burst_packets, result.possible);
        entry = {loss, burst_packets, result, true};
        return result;
    }

    static unsigned calculate_parity(unsigned data_packets, unsigned loss, bool key_frame,
                                     unsigned burst_packets, bool &possible) {
        const unsigned target_ppm = key_frame ? key_frame_failure_ppm : ordinary_failure_ppm;
        const unsigned max_parity = max_shards_per_block - data_packets;
        if (max_parity == 0) {
            possible = loss == 0 && burst_packets == 0;
            return 0;
        }
        const long double target = target_ppm / 1000000.0L;
        if (tail_probability(data_packets, max_parity, loss, burst_packets) > target) {
            possible = false;
            return max_parity;
        }
        possible = true;

        unsigned low = 0, high = max_parity;
        while (low < high) {
            const unsigned middle = low + (high - low) / 2;
            if (tail_probability(data_packets, middle, loss, burst_packets) <= target) high = middle;
            else low = middle + 1;
        }
        return low;
    }

    static long double tail_probability(unsigned data_packets, unsigned parity_packets,
                                         unsigned loss_basis_points, unsigned burst_packets) {
        if (parity_packets < burst_packets) return 1.0L;
        if (parity_packets == 0) return 1.0L - std::pow(1.0L - loss_basis_points / 10000.0L, data_packets);
        // B certain erasures plus independent loss on the remaining N-B
        // shards: failure iff Binomial(N-B,p) > R-B. This also covers a burst
        // that erased parity rather than data without counting it twice.
        const unsigned trials = data_packets + parity_packets - burst_packets;
        const unsigned first = parity_packets - burst_packets + 1;
        const long double p = loss_basis_points / 10000.0L;
        const long double q = 1.0L - p;
        if (p >= 1.0L) return 1.0L;
        if (q <= 0.0L) return 1.0L;

        long double term = std::exp(std::lgamma(static_cast<long double>(trials) + 1.0L)
            - std::lgamma(static_cast<long double>(first) + 1.0L)
            - std::lgamma(static_cast<long double>(trials - first) + 1.0L)
            + first * std::log(p) + (trials - first) * std::log(q));
        long double sum = term;
        for (unsigned losses = first; losses < trials; ++losses) {
            term *= static_cast<long double>(trials - losses) / (losses + 1) * p / q;
            sum += term;
        }
        return std::min(1.0L, sum);
    }
};

} // namespace oreach
