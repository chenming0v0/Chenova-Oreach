// SPDX-License-Identifier: GPL-3.0-only
#pragma once

#include <stddef.h>
#include <stdint.h>

/*
 * Fixed v1 payload codec for an optional, separately negotiated media-control
 * feedback message. This header deliberately does not assign an ENet packet
 * type or capability bit; those are owned by the upstream integration.
 *
 * Wire layout (68 bytes, network byte order):
 *   0..1   'V','F' magic; 2 version (1); 3 flags (bit0 sequence range,
 *          bit1 RTT valid, bit2 jitter valid; all other bits reserved/zero)
 *   4..11  stream_generation (u64)
 *   12..15 report_sequence (u32, serial arithmetic)
 *   16..19 window_us (u32, duration of this independent report window)
 *   20..21 first_sequence; 22..23 last_sequence (u16 RTP serials)
 *   24..27 round_trip_ms; 28..31 jitter_ms (u32, independently valid)
 *   32..35 received_bytes (u32, actual receiver-observed video datagram bytes)
 *   36..39 expected_packets; 40..43 received_packets; 44..47 missing_packets
 *   48..51 completed_blocks; 52..55 recovered_blocks; 56..59 failed_blocks
 *   60..63 timed_out_frames; 64..67 longest_gap (all u32)
 *
 * RTT/jitter originate at the receiver's live media ENet accessor. Sender
 * queue delay and same-window submitted bytes remain sender-local observations
 * and must be joined by the control handler, never guessed into this payload.
 * Receiver monotonic timestamps are intentionally not transmitted because the
 * sender's clock is not synchronized; report_sequence and window_us identify
 * the independent observation interval.
 */
#define OREACH_VIDEO_FEC_FEEDBACK_V1_SIZE ((size_t)68)
#define OREACH_VIDEO_FEC_FEEDBACK_V1_VERSION ((uint8_t)1)
#define OREACH_VIDEO_FEC_FEEDBACK_FLAG_SEQUENCE_RANGE ((uint8_t)0x01)
#define OREACH_VIDEO_FEC_FEEDBACK_FLAG_RTT_VALID ((uint8_t)0x02)
#define OREACH_VIDEO_FEC_FEEDBACK_FLAG_JITTER_VALID ((uint8_t)0x04)

typedef struct oreach_video_fec_feedback_v1 {
    uint64_t stream_generation;
    uint32_t report_sequence;
    uint32_t window_us;
    uint16_t first_sequence;
    uint16_t last_sequence;
    uint32_t round_trip_ms;
    uint32_t jitter_ms;
    uint32_t received_bytes;
    uint32_t expected_packets;
    uint32_t received_packets;
    uint32_t missing_packets;
    uint32_t completed_blocks;
    uint32_t recovered_blocks;
    uint32_t failed_blocks;
    uint32_t timed_out_frames;
    uint32_t longest_gap;
    uint8_t has_sequence_range;
    uint8_t has_round_trip;
    uint8_t has_jitter;
} oreach_video_fec_feedback_v1;

static inline void oreach_video_fec_feedback_write_u16(uint8_t* out, uint16_t value) {
    out[0] = (uint8_t)(value >> 8);
    out[1] = (uint8_t)value;
}

static inline uint16_t oreach_video_fec_feedback_read_u16(const uint8_t* in) {
    return (uint16_t)(((uint16_t)in[0] << 8) | (uint16_t)in[1]);
}

static inline void oreach_video_fec_feedback_write_u32(uint8_t* out, uint32_t value) {
    out[0] = (uint8_t)(value >> 24);
    out[1] = (uint8_t)(value >> 16);
    out[2] = (uint8_t)(value >> 8);
    out[3] = (uint8_t)value;
}

static inline uint32_t oreach_video_fec_feedback_read_u32(const uint8_t* in) {
    return ((uint32_t)in[0] << 24) | ((uint32_t)in[1] << 16) |
           ((uint32_t)in[2] << 8) | (uint32_t)in[3];
}

static inline void oreach_video_fec_feedback_write_u64(uint8_t* out, uint64_t value) {
    oreach_video_fec_feedback_write_u32(out, (uint32_t)(value >> 32));
    oreach_video_fec_feedback_write_u32(out + 4, (uint32_t)value);
}

static inline uint64_t oreach_video_fec_feedback_read_u64(const uint8_t* in) {
    return ((uint64_t)oreach_video_fec_feedback_read_u32(in) << 32) |
           (uint64_t)oreach_video_fec_feedback_read_u32(in + 4);
}

static inline int oreach_video_fec_feedback_valid(const oreach_video_fec_feedback_v1* value) {
    if (value == NULL || value->window_us == 0 || value->window_us > 2000000u) return 0;
    if (value->has_sequence_range > 1u || value->has_round_trip > 1u || value->has_jitter > 1u) return 0;
    if (!value->has_sequence_range && (value->first_sequence != 0 || value->last_sequence != 0)) return 0;
    if (!value->has_round_trip && value->round_trip_ms != 0) return 0;
    if (!value->has_jitter && value->jitter_ms != 0) return 0;
    if (value->received_packets > value->expected_packets) return 0;
    if (value->missing_packets != value->expected_packets - value->received_packets) return 0;
    if (value->longest_gap > value->missing_packets) return 0;
    if (value->recovered_blocks > value->completed_blocks) return 0;
    return 1;
}

/* Returns 1 on success; writes exactly the fixed v1 payload. */
static inline int oreach_video_fec_feedback_encode(
    const oreach_video_fec_feedback_v1* value, uint8_t* out, size_t out_size) {
    uint8_t flags = 0;
    if (!oreach_video_fec_feedback_valid(value) || out == NULL ||
        out_size != OREACH_VIDEO_FEC_FEEDBACK_V1_SIZE) return 0;
    if (value->has_sequence_range) flags |= OREACH_VIDEO_FEC_FEEDBACK_FLAG_SEQUENCE_RANGE;
    if (value->has_round_trip) flags |= OREACH_VIDEO_FEC_FEEDBACK_FLAG_RTT_VALID;
    if (value->has_jitter) flags |= OREACH_VIDEO_FEC_FEEDBACK_FLAG_JITTER_VALID;
    out[0] = (uint8_t)'V';
    out[1] = (uint8_t)'F';
    out[2] = OREACH_VIDEO_FEC_FEEDBACK_V1_VERSION;
    out[3] = flags;
    oreach_video_fec_feedback_write_u64(out + 4, value->stream_generation);
    oreach_video_fec_feedback_write_u32(out + 12, value->report_sequence);
    oreach_video_fec_feedback_write_u32(out + 16, value->window_us);
    oreach_video_fec_feedback_write_u16(out + 20, value->first_sequence);
    oreach_video_fec_feedback_write_u16(out + 22, value->last_sequence);
    oreach_video_fec_feedback_write_u32(out + 24, value->round_trip_ms);
    oreach_video_fec_feedback_write_u32(out + 28, value->jitter_ms);
    oreach_video_fec_feedback_write_u32(out + 32, value->received_bytes);
    oreach_video_fec_feedback_write_u32(out + 36, value->expected_packets);
    oreach_video_fec_feedback_write_u32(out + 40, value->received_packets);
    oreach_video_fec_feedback_write_u32(out + 44, value->missing_packets);
    oreach_video_fec_feedback_write_u32(out + 48, value->completed_blocks);
    oreach_video_fec_feedback_write_u32(out + 52, value->recovered_blocks);
    oreach_video_fec_feedback_write_u32(out + 56, value->failed_blocks);
    oreach_video_fec_feedback_write_u32(out + 60, value->timed_out_frames);
    oreach_video_fec_feedback_write_u32(out + 64, value->longest_gap);
    return 1;
}

/* Returns 1 on success; rejects truncated, extended, unknown-version, and invalid payloads. */
static inline int oreach_video_fec_feedback_decode(
    const uint8_t* bytes, size_t size, oreach_video_fec_feedback_v1* out) {
    oreach_video_fec_feedback_v1 value;
    const uint8_t known_flags = OREACH_VIDEO_FEC_FEEDBACK_FLAG_SEQUENCE_RANGE |
                                OREACH_VIDEO_FEC_FEEDBACK_FLAG_RTT_VALID |
                                OREACH_VIDEO_FEC_FEEDBACK_FLAG_JITTER_VALID;
    if (bytes == NULL || out == NULL || size != OREACH_VIDEO_FEC_FEEDBACK_V1_SIZE ||
        bytes[0] != (uint8_t)'V' || bytes[1] != (uint8_t)'F' ||
        bytes[2] != OREACH_VIDEO_FEC_FEEDBACK_V1_VERSION || (bytes[3] & (uint8_t)~known_flags) != 0) return 0;
    value.stream_generation = oreach_video_fec_feedback_read_u64(bytes + 4);
    value.report_sequence = oreach_video_fec_feedback_read_u32(bytes + 12);
    value.window_us = oreach_video_fec_feedback_read_u32(bytes + 16);
    value.first_sequence = oreach_video_fec_feedback_read_u16(bytes + 20);
    value.last_sequence = oreach_video_fec_feedback_read_u16(bytes + 22);
    value.round_trip_ms = oreach_video_fec_feedback_read_u32(bytes + 24);
    value.jitter_ms = oreach_video_fec_feedback_read_u32(bytes + 28);
    value.received_bytes = oreach_video_fec_feedback_read_u32(bytes + 32);
    value.expected_packets = oreach_video_fec_feedback_read_u32(bytes + 36);
    value.received_packets = oreach_video_fec_feedback_read_u32(bytes + 40);
    value.missing_packets = oreach_video_fec_feedback_read_u32(bytes + 44);
    value.completed_blocks = oreach_video_fec_feedback_read_u32(bytes + 48);
    value.recovered_blocks = oreach_video_fec_feedback_read_u32(bytes + 52);
    value.failed_blocks = oreach_video_fec_feedback_read_u32(bytes + 56);
    value.timed_out_frames = oreach_video_fec_feedback_read_u32(bytes + 60);
    value.longest_gap = oreach_video_fec_feedback_read_u32(bytes + 64);
    value.has_sequence_range = (uint8_t)((bytes[3] & OREACH_VIDEO_FEC_FEEDBACK_FLAG_SEQUENCE_RANGE) != 0);
    value.has_round_trip = (uint8_t)((bytes[3] & OREACH_VIDEO_FEC_FEEDBACK_FLAG_RTT_VALID) != 0);
    value.has_jitter = (uint8_t)((bytes[3] & OREACH_VIDEO_FEC_FEEDBACK_FLAG_JITTER_VALID) != 0);
    if (!oreach_video_fec_feedback_valid(&value)) return 0;
    *out = value;
    return 1;
}

/* RFC-style u32 serial arithmetic; equal and exactly-half-range are not newer. */
static inline int oreach_video_fec_feedback_sequence_is_newer(uint32_t candidate, uint32_t previous) {
    const uint32_t distance = candidate - previous;
    return distance != 0u && distance < 0x80000000u;
}

/* A decoded report is admissible only for the currently active stream generation. */
static inline int oreach_video_fec_feedback_matches_generation(
    const oreach_video_fec_feedback_v1* value, uint64_t active_generation) {
    return value != NULL && value->stream_generation == active_generation;
}
