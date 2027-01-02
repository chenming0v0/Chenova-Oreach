// SPDX-License-Identifier: GPL-3.0-only
#include "../../../engine/video_fec_feedback.h"
#include <algorithm>
#include <array>
#include <cassert>
#include <cstdint>
#include <iostream>
#include <limits>

// Standalone, deterministic codec checks; no network or media session starts.
// Negotiation/transport and the caller's last-accepted sequence state are not
// implemented here: these checks exercise only the actual shared codec/helpers.
namespace {
using Feedback = oreach_video_fec_feedback_v1;
using Wire = std::array<std::uint8_t, OREACH_VIDEO_FEC_FEEDBACK_V1_SIZE>;

Feedback example() {
    Feedback value{};
    value.stream_generation = UINT64_C(0x0102030405060708);
    value.report_sequence = UINT32_C(0xfefdfcfb);
    value.window_us = 100000;
    value.first_sequence = 0xfffe;
    value.last_sequence = 3; // The covered RTP interval crosses u16 wrap.
    value.round_trip_ms = 36;
    value.jitter_ms = 7;
    value.received_bytes = UINT32_C(0x01020304);
    value.expected_packets = 6;
    value.received_packets = 4;
    value.missing_packets = 2;
    value.completed_blocks = 32;
    value.recovered_blocks = 16;
    value.failed_blocks = 3;
    value.timed_out_frames = 1;
    value.longest_gap = 2;
    value.has_sequence_range = 1;
    value.has_round_trip = 1;
    value.has_jitter = 1;
    return value;
}

void equal_fields(const Feedback& a, const Feedback& b) {
    // Never compare native struct padding or use its sizeof as a wire contract.
    assert(a.stream_generation == b.stream_generation);
    assert(a.report_sequence == b.report_sequence);
    assert(a.window_us == b.window_us);
    assert(a.first_sequence == b.first_sequence);
    assert(a.last_sequence == b.last_sequence);
    assert(a.round_trip_ms == b.round_trip_ms);
    assert(a.jitter_ms == b.jitter_ms);
    assert(a.received_bytes == b.received_bytes);
    assert(a.expected_packets == b.expected_packets);
    assert(a.received_packets == b.received_packets);
    assert(a.missing_packets == b.missing_packets);
    assert(a.completed_blocks == b.completed_blocks);
    assert(a.recovered_blocks == b.recovered_blocks);
    assert(a.failed_blocks == b.failed_blocks);
    assert(a.timed_out_frames == b.timed_out_frames);
    assert(a.longest_gap == b.longest_gap);
    assert(a.has_sequence_range == b.has_sequence_range);
    assert(a.has_round_trip == b.has_round_trip);
    assert(a.has_jitter == b.has_jitter);
}

Wire encode(const Feedback& value) {
    Wire bytes{};
    assert(oreach_video_fec_feedback_encode(&value, bytes.data(), bytes.size()));
    return bytes;
}

void reject_decode(const std::uint8_t* bytes, std::size_t size) {
    auto output = example();
    const auto before = output;
    assert(!oreach_video_fec_feedback_decode(bytes, size, &output));
    equal_fields(output, before); // A rejected packet cannot publish partial state.
}

void reject_value(const Feedback& value) {
    Wire output;
    output.fill(0xa5);
    const auto before = output;
    assert(!oreach_video_fec_feedback_valid(&value));
    assert(!oreach_video_fec_feedback_encode(&value, output.data(), output.size()));
    assert(output == before);
}

// Deliberately independent of the production endian writer for invalid inputs.
void overwrite_u32(Wire& bytes, std::size_t offset, std::uint32_t value) {
    bytes[offset] = static_cast<std::uint8_t>(value >> 24);
    bytes[offset + 1] = static_cast<std::uint8_t>(value >> 16);
    bytes[offset + 2] = static_cast<std::uint8_t>(value >> 8);
    bytes[offset + 3] = static_cast<std::uint8_t>(value);
}

void golden_layout_and_alignment() {
    static_assert(OREACH_VIDEO_FEC_FEEDBACK_V1_SIZE == 68);
    // A literal byte oracle catches matching encoder/decoder endian mistakes.
    const Wire expected{{
        0x56, 0x46, 0x01, 0x07, 0x01, 0x02, 0x03, 0x04,
        0x05, 0x06, 0x07, 0x08, 0xfe, 0xfd, 0xfc, 0xfb,
        0x00, 0x01, 0x86, 0xa0, 0xff, 0xfe, 0x00, 0x03,
        0x00, 0x00, 0x00, 0x24, 0x00, 0x00, 0x00, 0x07,
        0x01, 0x02, 0x03, 0x04, 0x00, 0x00, 0x00, 0x06,
        0x00, 0x00, 0x00, 0x04, 0x00, 0x00, 0x00, 0x02,
        0x00, 0x00, 0x00, 0x20, 0x00, 0x00, 0x00, 0x10,
        0x00, 0x00, 0x00, 0x03, 0x00, 0x00, 0x00, 0x01,
        0x00, 0x00, 0x00, 0x02,
    }};
    assert(encode(example()) == expected);
    Feedback decoded{};
    assert(oreach_video_fec_feedback_decode(expected.data(), expected.size(), &decoded));
    equal_fields(decoded, example());

    // Datagram payloads need not satisfy native u32/u64 alignment.
    std::array<std::uint8_t, OREACH_VIDEO_FEC_FEEDBACK_V1_SIZE + 2> guarded;
    guarded.fill(0xa5);
    const auto value = example();
    assert(oreach_video_fec_feedback_encode(&value, guarded.data() + 1, expected.size()));
    assert(guarded.front() == 0xa5 && guarded.back() == 0xa5);
    assert(std::equal(expected.begin(), expected.end(), guarded.begin() + 1));
    assert(oreach_video_fec_feedback_decode(guarded.data() + 1, expected.size(), &decoded));
    equal_fields(decoded, value);
}

void invalid_lengths_headers_and_legacy() {
    const auto bytes = encode(example());
    const auto value = example();
    for (std::size_t length = 0; length < bytes.size(); ++length) {
        reject_decode(bytes.data(), length);
        Wire untouched;
        untouched.fill(0xa5);
        const auto before = untouched;
        assert(!oreach_video_fec_feedback_encode(&value, untouched.data(), length));
        assert(untouched == before);
    }
    std::array<std::uint8_t, OREACH_VIDEO_FEC_FEEDBACK_V1_SIZE + 1> extended{};
    std::copy(bytes.begin(), bytes.end(), extended.begin());
    reject_decode(extended.data(), extended.size());
    assert(!oreach_video_fec_feedback_encode(&value, extended.data(), extended.size()));
    reject_decode(nullptr, bytes.size());
    assert(!oreach_video_fec_feedback_decode(bytes.data(), bytes.size(), nullptr));
    assert(!oreach_video_fec_feedback_encode(nullptr, extended.data(), bytes.size()));
    assert(!oreach_video_fec_feedback_encode(&value, nullptr, bytes.size()));
    assert(!oreach_video_fec_feedback_valid(nullptr));

    // Legacy SS_FRAME_FEC_STATUS is a different payload, not a v1 prefix.
    // This 21-byte BE fixture follows pinned common-c Video.h field order:
    // frame, highest/contiguous/missing, data/parity/rx-data/rx-parity, pct/block/count.
    const std::array<std::uint8_t, 21> legacy{{
        0, 0, 0, 1, 0, 25, 0, 20, 0, 1, 0, 20, 0, 4, 0, 19, 0, 4, 20, 0, 1,
    }};
    reject_decode(legacy.data(), legacy.size());
    // Reject the superseded draft length as well; never parse it as current v1.
    reject_decode(bytes.data(), 48);
    reject_decode(bytes.data(), 64);
    for (const auto version : {std::uint8_t{0}, std::uint8_t{2}, std::uint8_t{255}}) {
        auto changed = bytes;
        changed[2] = version;
        reject_decode(changed.data(), changed.size());
    }
    for (const auto flag : {std::uint8_t{8}, std::uint8_t{0x80}}) {
        auto changed = bytes;
        changed[3] |= flag;
        reject_decode(changed.data(), changed.size());
    }
    for (std::size_t index = 0; index < 2; ++index) {
        auto changed = bytes;
        changed[index] ^= 0xff;
        reject_decode(changed.data(), changed.size());
    }
    // A correct-size old/unknown payload must also pass magic, not just size.
    Wire unknown{};
    reject_decode(unknown.data(), unknown.size());
}

void invalid_fields_and_boundaries() {
    const auto valid = example();
    auto changed = valid;
    changed.window_us = 0; reject_value(changed);
    changed = valid; changed.window_us = 2000001; reject_value(changed);
    changed = valid; changed.has_sequence_range = 2; reject_value(changed);
    changed = valid; changed.has_round_trip = 2; reject_value(changed);
    changed = valid; changed.has_jitter = 2; reject_value(changed);
    changed = valid; changed.has_sequence_range = 0; reject_value(changed);
    changed = valid; changed.has_round_trip = 0; reject_value(changed);
    changed = valid; changed.has_jitter = 0; reject_value(changed);
    changed = valid; changed.received_packets = 7; reject_value(changed);
    changed = valid; changed.missing_packets = 1; reject_value(changed);
    changed = valid; changed.longest_gap = 3; reject_value(changed);
    changed = valid; changed.recovered_blocks = 33; reject_value(changed);

    // The same constraints must be checked by decode, not encode alone.
    for (const auto& field : std::array<std::array<std::uint32_t, 2>, 6>{{
             {{16, 0}}, {{16, 2000001}}, {{40, 7}}, {{44, 1}}, {{64, 3}}, {{52, 33}},
         }}) {
        auto bytes = encode(valid);
        overwrite_u32(bytes, field[0], field[1]);
        reject_decode(bytes.data(), bytes.size());
    }
    for (const auto absent : {std::uint8_t{1}, std::uint8_t{2}, std::uint8_t{4}}) {
        auto bytes = encode(valid);
        bytes[3] &= static_cast<std::uint8_t>(~absent);
        reject_decode(bytes.data(), bytes.size());
    }

    // A window with no sequence/RTT sample is representable, not a fabricated
    // zero-latency path sample. Interpreting no video belongs to the controller.
    Feedback empty{};
    empty.window_us = 1;
    Feedback decoded{};
    auto bytes = encode(empty);
    assert(bytes[3] == 0);
    assert(oreach_video_fec_feedback_decode(bytes.data(), bytes.size(), &decoded));
    equal_fields(decoded, empty);
    empty.window_us = 2000000;
    bytes = encode(empty);
    assert(oreach_video_fec_feedback_decode(bytes.data(), bytes.size(), &decoded));
    equal_fields(decoded, empty);

    // RTT and jitter validity are independent; no coupled flag requirement.
    for (unsigned mask = 0; mask < 4; ++mask) {
        auto independent = valid;
        independent.has_round_trip = static_cast<std::uint8_t>((mask & 1u) != 0);
        independent.has_jitter = static_cast<std::uint8_t>((mask & 2u) != 0);
        if (!independent.has_round_trip) independent.round_trip_ms = 0;
        if (!independent.has_jitter) independent.jitter_ms = 0;
        bytes = encode(independent);
        assert(oreach_video_fec_feedback_decode(bytes.data(), bytes.size(), &decoded));
        equal_fields(decoded, independent);
    }

    // Full-width counters must not overflow expected-received consistency.
    auto limits = valid;
    // Exercise the inclusive window ceiling together with a maximum continuous
    // loss run through the actual wire round trip below.
    limits.window_us = 2000000;
    limits.expected_packets = std::numeric_limits<std::uint32_t>::max();
    limits.received_packets = 0;
    limits.missing_packets = limits.expected_packets;
    limits.longest_gap = limits.missing_packets;
    limits.received_bytes = std::numeric_limits<std::uint32_t>::max();
    limits.round_trip_ms = std::numeric_limits<std::uint32_t>::max();
    limits.jitter_ms = std::numeric_limits<std::uint32_t>::max();
    bytes = encode(limits);
    assert(oreach_video_fec_feedback_decode(bytes.data(), bytes.size(), &decoded));
    equal_fields(decoded, limits);
    limits.missing_packets = 0; reject_value(limits);
}

void report_serials_and_generation() {
    struct SerialCase { std::uint32_t candidate, previous; bool newer; };
    const SerialCase cases[]{
        {1, 0, true}, {0, 0, false}, {42, 42, false}, {41, 42, false},
        {0, UINT32_MAX, true}, {1, UINT32_MAX, true}, {UINT32_MAX, 0, false},
        {0x7fffffffu, 0, true}, {0x80000000u, 0, false},
        {0, 0x80000000u, false}, {0x80000001u, 0, false},
        {0, 0x80000001u, true},
    };
    for (const auto& item : cases) {
        assert((oreach_video_fec_feedback_sequence_is_newer(item.candidate, item.previous) != 0)
               == item.newer);
    }
    for (const auto sequence : {UINT32_MAX - 1u, UINT32_MAX, 0u, 1u}) {
        auto value = example();
        value.report_sequence = sequence;
        const auto bytes = encode(value);
        Feedback decoded{};
        assert(oreach_video_fec_feedback_decode(bytes.data(), bytes.size(), &decoded));
        equal_fields(decoded, value);
    }
    auto value = example();
    assert(oreach_video_fec_feedback_matches_generation(&value, value.stream_generation));
    assert(!oreach_video_fec_feedback_matches_generation(&value, value.stream_generation - 1));
    assert(!oreach_video_fec_feedback_matches_generation(&value, value.stream_generation + 1));
    assert(!oreach_video_fec_feedback_matches_generation(nullptr, value.stream_generation));
    value.stream_generation = 0;
    assert(oreach_video_fec_feedback_matches_generation(&value, 0));
    assert(!oreach_video_fec_feedback_matches_generation(&value, UINT64_MAX));
    value.stream_generation = UINT64_MAX;
    assert(oreach_video_fec_feedback_matches_generation(&value, UINT64_MAX));
    assert(!oreach_video_fec_feedback_matches_generation(&value, 0));
    // Generation is an opaque equality token, never report-sequence arithmetic.
}
} // namespace

int main() {
    golden_layout_and_alignment();
    invalid_lengths_headers_and_legacy();
    invalid_fields_and_boundaries();
    report_serials_and_generation();
    std::cout << "video FEC feedback codec, invalid/legacy payloads, serial wrap and generation checks passed\n";
}
