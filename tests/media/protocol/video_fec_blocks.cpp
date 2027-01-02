// SPDX-License-Identifier: AGPL-3.0-only
#include "../../../engine/host/video_fec_blocks.h"
#include "../../../engine/host/video_protection.h"
#include <algorithm>
#include <cassert>
#include <initializer_list>
#include <cmath>

// Independent finite-binomial sum checks the burst + background-loss model;
// it deliberately does not call the production probability implementation.
static long double burst_failure(unsigned k, unsigned r, unsigned loss, unsigned burst) {
    if (r < burst) return 1;
    const auto trials = k + r - burst;
    const auto p = loss / 10000.0L;
    const auto q = 1 - p;
    auto term = std::pow(q, trials);
    long double tail = 0;
    for (unsigned lost = 0; lost <= trials; ++lost) {
        if (lost + burst > r) tail += term;
        if (lost < trials) term *= (trials - lost) * p / ((lost + 1) * q);
    }
    return tail;
}

int main() {
    using Blocks = oreach::VideoFecBlocks;

    // Pacing charges the actual post-replacement codec bytes. Headers and the
    // final shard's padding belong only to the datagram cost in the numerator.
    // Exercise both sides of the short-frame-header packet boundary, base FEC,
    // minimum parity, encryption prefixes, and a multi-block frame.
    constexpr std::size_t payload_capacity = 1000;
    constexpr std::size_t raw_header = 32;
    constexpr std::size_t short_header = 8;
    constexpr std::size_t blocksize = payload_capacity + raw_header;
    constexpr std::int64_t video_bps = 10'000'000;
    for (const std::size_t encoded : {std::size_t{1}, payload_capacity - short_header,
                                     payload_capacity - short_header + 1,
                                     2 * payload_capacity - short_header - 1,
                                     240 * payload_capacity - short_header - 1}) {
        const auto data = (encoded + short_header + payload_capacity - 1) / payload_capacity;
        const auto with_headers = encoded + short_header + data * raw_header;
        for (const unsigned base_percent : {0u, 20u}) {
            for (const unsigned minimum : {0u, 2u}) {
                const auto layout = Blocks::frame_blocks(with_headers, blocksize, base_percent, minimum);
                assert(layout.valid());
                unsigned parity = 0;
                for (unsigned i = 0; i < layout.count; ++i)
                    parity += base_percent == 0 ? 0u : (std::max)(minimum,
                        (layout.data_packets[i] * base_percent + 99u) / 100u);
                for (const std::size_t prefix : {std::size_t{0}, std::size_t{32}}) {
                    const auto wire_bytes = (data + parity) * (blocksize + prefix);
                    const auto expected = static_cast<std::int64_t>(video_bps * wire_bytes / encoded);
                    assert(Blocks::pacing_rate_bps(video_bps, encoded, wire_bytes) == expected);
                    assert(Blocks::pacing_rate_bps(video_bps, encoded, wire_bytes, 500'000) == expected + 500'000);
                    // Rounded source capacity would underpace every non-full
                    // last packet, especially one-byte encoded frames.
                    assert(expected > static_cast<std::int64_t>(video_bps * wire_bytes / (data * payload_capacity)));
                }
            }
        }
    }
    assert(Blocks::pacing_rate_bps(0, 0, 0) == 1);
    assert(Blocks::pacing_rate_bps(video_bps, 0, 1000) == video_bps * 1000);
    assert(Blocks::pacing_rate_bps(video_bps, 1, 1000, -1) == video_bps * 1000);
    assert(Blocks::pacing_rate_bps((std::numeric_limits<std::int64_t>::max)(), 1,
                                 (std::numeric_limits<std::size_t>::max)()) == Blocks::max_pacing_rate_bps);
    assert(Blocks::pacing_rate_bps(video_bps, 1000, 1000,
                                 (std::numeric_limits<std::int64_t>::max)()) == Blocks::max_pacing_rate_bps);

    // At 10.50% packet loss, meet the ordinary/key-frame block failure targets.
    assert(Blocks::required_parity(20, 1050, false) == 9);
    assert(Blocks::required_parity(20, 1050, true) == 11);
    assert(Blocks::required_parity(50, 1050, false) == 15);
    assert(Blocks::required_parity(50, 1050, true) == 18);

    // Probability and representability extremes, plus invalid block sizes.
    assert(Blocks::required_parity(20, 0, false) == 0);
    assert(Blocks::required_parity(20, 10000, false) == 235);
    assert(Blocks::required_parity(255, 1050, true) == 0);
    assert(Blocks::required_parity(0, 1050, false) == 0);
    assert(Blocks::required_parity(256, 1050, false) == 0);
    // Inputs above 100% are clamped to the 100% loss boundary.
    assert(Blocks::required_parity(20, 10001, true) == 235);

    // Frame partitioning is balanced, bounded to four RS blocks, and rejects
    // empty/oversized frames. The largest legal frame is exactly 4 x 255.
    const auto one = Blocks::frame_blocks(1);
    assert(one.valid() && one.count == 1 && one.data_packets[0] == 1);
    const auto exact = Blocks::frame_blocks(255);
    assert(exact.valid() && exact.count == 1 && exact.data_packets[0] == 255);
    const auto split = Blocks::frame_blocks(256);
    assert(split.valid() && split.count == 2);
    assert(split.data_packets[0] == 128 && split.data_packets[1] == 128);
    const auto twice = Blocks::frame_blocks(510);
    assert(twice.valid() && twice.count == 2);
    assert(twice.data_packets[0] == 255 && twice.data_packets[1] == 255);
    const auto triple = Blocks::frame_blocks(765);
    assert(triple.valid() && triple.count == 3);
    for (unsigned i = 0; i < triple.count; ++i) assert(triple.data_packets[i] == 255);
    const auto four = Blocks::frame_blocks(766);
    assert(four.valid() && four.count == 4);
    assert(four.data_packets[0] == 192 && four.data_packets[1] == 192);
    assert(four.data_packets[2] == 192 && four.data_packets[3] == 190);
    const auto almost = Blocks::frame_blocks(1019);
    assert(almost.valid() && almost.count == 4);
    assert(almost.data_packets[0] == 255 && almost.data_packets[1] == 255);
    assert(almost.data_packets[2] == 255 && almost.data_packets[3] == 254);
    const auto maximum = Blocks::frame_blocks(1020);
    assert(maximum.valid() && maximum.count == 4);
    for (unsigned i = 0; i < maximum.count; ++i) assert(maximum.data_packets[i] == 255);
    assert(!Blocks::frame_blocks(0).valid());
    assert(!Blocks::frame_blocks(1021).valid());

    // The smallest integer field must produce at least R under the wire rule
    // ceil(K * percentage / 100), retain base, and obey the shard limit.
    assert(Blocks::percentage_for(20, 9) == 41);
    assert(Blocks::percentage_for(50, 15) == 29);
    assert(Blocks::percentage_for(3, 1) == 1);
    assert(Blocks::percentage_for(20, 9, 50) == 50);
    assert(Blocks::percentage_for(20, 9, 2000) == 1175);
    assert(Blocks::percentage_for(20, 1000) == 1171);
    assert(Blocks::percentage_for(255, 1, 20) == 0);
    assert(Blocks::percentage_for(0, 1) == 0);
    assert(Blocks::percentage_for(256, 1) == 0);

    // Invert the real encoder rounding independently: every selected percent
    // stays legal and is minimal when it can represent the requested R.
    for (unsigned k = 1; k <= 255; ++k) {
        for (unsigned r = 0; r <= 255 - k; ++r) {
            const auto pct = Blocks::percentage_for(k, r);
            const auto generated = (k * pct + 99) / 100;
            assert(k + generated <= 255);
            if (generated >= r) {
                assert(pct == 0 || (k * (pct - 1) + 99) / 100 < r);
            } else {
                // No whole percent can reach R without exceeding 255 shards.
                assert(pct == (255 - k) * 100 / k);
            }
        }
    }

    // Candidate percentages determine the real layout; a 240-packet frame
    // must split instead of clipping base=20 to the single-block 6% ceiling.
    constexpr unsigned packet_bytes = 1024;
    const auto protected_240 = Blocks::frame_blocks(240 * packet_bytes, packet_bytes, 20, 2);
    assert(protected_240.valid() && protected_240.count == 2);
    assert(protected_240.data_packets[0] == 120 && protected_240.data_packets[1] == 120);
    const auto base_240 = Blocks::frame_plan(240 * packet_bytes, packet_bytes, 0, false, 20, 2);
    assert(base_240.valid() && base_240.target_met && base_240.percentage == 20);
    assert(base_240.blocks.count == 2);

    // Exact byte alignment differs from simply balancing rounded packet count:
    // 150 full packets plus one byte split three ways is 50/50/51, not 51/51/49.
    const auto partial = Blocks::frame_blocks(150 * packet_bytes + 1, packet_bytes, 240, 2);
    assert(partial.valid() && partial.count == 3);
    assert(partial.data_packets[0] == 50 && partial.data_packets[1] == 50);
    assert(partial.data_packets[2] == 51);
    const auto full = Blocks::frame_blocks(151 * packet_bytes, packet_bytes, 240, 2);
    assert(full.valid() && full.count == 3);
    assert(full.data_packets[0] == 51 && full.data_packets[1] == 51);
    assert(full.data_packets[2] == 49);
    assert(!Blocks::frame_blocks(1, 0, 20, 2).valid());
    assert(!Blocks::frame_blocks(1, packet_bytes, 241, 2).valid());
    assert(!Blocks::frame_blocks(1021 * packet_bytes, packet_bytes, 0).valid());

    const auto ordinary_20 = Blocks::frame_plan(20 * packet_bytes, packet_bytes, 1050, false, 0);
    const auto key_20 = Blocks::frame_plan(20 * packet_bytes, packet_bytes, 1050, true, 0);
    const auto ordinary_50 = Blocks::frame_plan(50 * packet_bytes, packet_bytes, 1050, false, 0);
    const auto key_50 = Blocks::frame_plan(50 * packet_bytes, packet_bytes, 1050, true, 0);
    assert(ordinary_20.target_met && ordinary_20.percentage == 41);
    assert(key_20.target_met && key_20.percentage == 51);
    assert(ordinary_50.target_met && ordinary_50.percentage == 29);
    assert(key_50.target_met && key_50.percentage == 35);

    // One frame-wide field must cover every actual block after ceil rounding.
    for (const unsigned frame_packets : {240u, 511u}) {
        const auto plan = Blocks::frame_plan(frame_packets * packet_bytes, packet_bytes, 1050, false, 20, 2);
        assert(plan.valid() && plan.target_met && plan.percentage >= 20 && plan.percentage <= 200);
        for (unsigned i = 0; i < plan.blocks.count; ++i) {
            const auto k = plan.blocks.data_packets[i];
            const auto generated = std::max(2u, (k * plan.percentage + 99) / 100);
            assert(k + generated <= 255);
            assert(generated >= Blocks::required_parity(k, 1050, false));
        }
    }

    // Reaching a legal protocol ceiling must remain visibly distinguishable
    // from satisfying the probability target (including the 4x255 data limit).
    const auto unreachable = Blocks::frame_plan(20 * packet_bytes, packet_bytes, 10000, false, 20, 2);
    assert(unreachable.valid() && !unreachable.target_met && unreachable.percentage == 200);
    const auto saturated = Blocks::frame_plan(1020 * packet_bytes, packet_bytes, 1050, true, 20, 2);
    assert(saturated.valid() && !saturated.target_met && saturated.percentage == 0);
    assert(saturated.blocks.count == 4);
    assert(!Blocks::frame_plan(1021 * packet_bytes, packet_bytes, 1050, false, 20, 2).valid());
    const auto tiny = Blocks::frame_plan(1, packet_bytes, 0, false, 20, 2);
    assert(tiny.valid() && tiny.target_met && tiny.percentage == 20);
    assert(tiny.blocks.count == 1 && tiny.blocks.data_packets[0] == 1);
    assert(std::max(2u, (tiny.percentage + 99) / 100) == 2);

    // A recovery floor is independent of loss probability and negotiated
    // minimum parity. Zero loss may still need useful parity for burst repair.
    const auto recovery_floor = Blocks::frame_plan(20 * packet_bytes, packet_bytes, 0, false, 0, 0, 4);
    assert(recovery_floor.valid() && recovery_floor.target_met && recovery_floor.percentage == 16);
    assert(recovery_floor.blocks.count == 1 && recovery_floor.blocks.data_packets[0] == 20);
    assert((20 * recovery_floor.percentage + 99) / 100 == 4);
    const auto floor_over_limit = Blocks::frame_plan(20 * packet_bytes, packet_bytes, 0, false, 0, 0, 41);
    assert(floor_over_limit.valid() && !floor_over_limit.target_met && floor_over_limit.percentage == 200);
    assert((20 * floor_over_limit.percentage + 99) / 100 == 40);
    const auto zero_floor = Blocks::frame_plan(20 * packet_bytes, packet_bytes, 0, false, 0, 0, 0);
    const auto default_floor = Blocks::frame_plan(20 * packet_bytes, packet_bytes, 0, false, 0);
    assert(zero_floor.valid() && zero_floor.target_met && zero_floor.percentage == 0);
    assert(default_floor.valid() && default_floor.target_met && default_floor.percentage == zero_floor.percentage);

    // A fixed erasure burst consumes parity before random losses on every
    // remaining data/parity shard. Verify the probability bound and minimal R,
    // including cache reuse after changing only burst size or frame priority.
    for (const unsigned k : {20u, 50u}) {
        for (const unsigned burst : {0u, 4u, 8u, 16u}) {
            for (const bool key : {false, true}) {
                const auto r = Blocks::required_parity(k, 1050, key, burst);
                const auto target = (key ? Blocks::key_frame_failure_ppm :
                    Blocks::ordinary_failure_ppm) / 1000000.0L;
                assert(k + r <= 255 && r >= burst);
                assert(burst_failure(k, r, 1050, burst) <= target);
                if (r) assert(burst_failure(k, r - 1, 1050, burst) > target);
                if (burst) assert(r > burst && r > Blocks::required_parity(k, 1050, key));
                const auto plan = Blocks::frame_plan(k * packet_bytes, packet_bytes, 1050,
                                                     key, 20, 2, burst);
                assert(plan.valid() && plan.target_met);
                for (unsigned i = 0; i < plan.blocks.count; ++i) {
                    const auto block_k = plan.blocks.data_packets[i];
                    const auto parity = std::max(2u, (block_k * plan.percentage + 99u) / 100u);
                    assert(block_k + parity <= 255);
                    assert(burst_failure(block_k, parity, 1050, burst) <= target);
                }
            }
        }
    }
    // A legal percentage ceiling cannot disguise an impossible burst budget.
    const auto impossible_burst = Blocks::frame_plan(20 * packet_bytes, packet_bytes,
                                                      1050, false, 20, 2, 254);
    assert(impossible_burst.valid() && !impossible_burst.target_met && impossible_burst.percentage == 200);
    assert(Blocks::required_parity(20, 1050, false) == 9); // burst cache key reset

    // Disabled feedback/base protection stays at the legacy zero percentage.
    const oreach::VideoProtection disabled(6000, 0, false);
    assert(disabled.percentage(false, 20) == 0);

    // No-loss operation with a zero base requests no parity either.
    assert(Blocks::percentage_for(20, Blocks::required_parity(20, 0, false), 0) == 0);
    const auto no_fec = Blocks::frame_plan(1, packet_bytes, 0, false, 0, 2);
    assert(no_fec.valid() && no_fec.target_met && no_fec.percentage == 0);
}
