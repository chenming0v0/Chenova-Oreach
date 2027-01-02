// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.JsonObject
import kotlin.time.TimeMark
import kotlin.time.Duration.Companion.seconds

data class MediaDisplayInfo(val id: String, val name: String, val width: Int, val height: Int,
    val scalePercent: Int, val virtual: Boolean)

data class VideoReceiveDiagnostics(
    val windowStartUs: ULong, val windowEndUs: ULong,
    val expectedPackets: ULong, val receivedPackets: ULong, val missingPackets: ULong,
    val receivedBytes: ULong, val recoveredBytes: ULong,
    val outOfOrderPackets: ULong, val latePackets: ULong,
    val recoveredBlocks: ULong, val completedBlocks: ULong, val failedBlocks: ULong,
    val timedOutFrames: ULong, val currentGap: UInt, val longestGap: UInt,
) {
    val windowUs get() = windowEndUs - windowStartUs
}

data class PresentationTimingDiagnostics(
    val windowStartUs: ULong, val windowEndUs: ULong, val intervalCount: ULong,
    val p50IntervalUs: ULong, val p95IntervalUs: ULong, val p99IntervalUs: ULong,
    val maxIntervalUs: ULong, val stallOver100Ms: ULong, val sourceFrameIndexGaps: ULong,
) {
    val windowUs get() = windowEndUs - windowStartUs
}

private fun JsonObject.unsigned(key: String): ULong? = text(key)?.toULongOrNull()

/** 同一媒体目标的原生采样；字节增量计算码率，重复轮询不能延长样本有效期。 */
class MediaTelemetry internal constructor(
    private val sessionId: String, private val target: MediaTarget, private val wire: ULong,
    val display: MediaDisplayInfo?, val transport: String?,
    private val instance: ULong?, private val bytes: ULong?, private val timeUs: ULong?, private val observedAt: TimeMark,
    private val measuredMbps: Float?, private val measuredRtt: Int?, private val measuredLoss: Float?,
    val frameSize: StreamResolution?, val supportsLocalCursor: Boolean,
    private val measuredVideoReceiveDiagnostics: VideoReceiveDiagnostics?,
    private val measuredPresentationTimingDiagnostics: PresentationTimingDiagnostics?,
) {
    internal fun matches(state: MediaUiState) = state.authorization?.sessionId == sessionId &&
        state.authorization?.generation == target.generation && state.target == target && state.wireMediaId == wire
    private fun fresh() = observedAt.elapsedNow() < 3.seconds
    val bitrateMbps get() = measuredMbps?.takeIf { fresh() }
    val roundTripMs get() = measuredRtt?.takeIf { fresh() }
    val packetLossPercent get() = measuredLoss?.takeIf { fresh() }
    val resolution get() = frameSize?.takeIf { fresh() }?.let { "${it.width} × ${it.height}" }
    val videoReceiveDiagnostics get() = measuredVideoReceiveDiagnostics?.takeIf { fresh() }
    val presentationTimingDiagnostics get() = measuredPresentationTimingDiagnostics?.takeIf { fresh() }

    internal companion object {
        fun sample(state: MediaUiState, value: JsonObject, now: TimeMark): MediaTelemetry? {
            val auth = state.authorization ?: return null
            val target = state.target ?: return null
            val wire = state.wireMediaId ?: return null
            val previous = state.telemetry?.takeIf { it.matches(state) }
            val display = (value["display"] as? JsonObject)?.let { d ->
                val width = d.integer("width")?.toInt()?.takeIf { it in 1..32767 } ?: return@let null
                val height = d.integer("height")?.toInt()?.takeIf { it in 1..32767 } ?: return@let null
                MediaDisplayInfo(d.text("display_id").orEmpty(), d.text("name").orEmpty().ifBlank { "远端显示屏" },
                    width, height, ((d.integer("scale_milli") ?: 1000L) / 10).toInt(), d.flag("virtual_display"))
            }
            val transport = when ((value["route"] as? JsonObject)?.text("kind")) {
                "quic" -> "QUIC"; "tailnet" -> "Tailscale"; else -> null
            }
            val statistics = value["statistics"] as? JsonObject
            val r = statistics?.get("reception") as? JsonObject
            val receiveDiagnostics = (r?.get("video_receive") as? JsonObject)?.let { snapshot ->
                val start = snapshot.unsigned("window_start_us") ?: return@let null
                val end = snapshot.unsigned("window_end_us")?.takeIf { it > start } ?: return@let null
                val expected = snapshot.unsigned("expected_packets") ?: return@let null
                val received = snapshot.unsigned("received_packets")?.takeIf { it <= expected } ?: return@let null
                val missing = snapshot.unsigned("missing_packets")?.takeIf { it == expected - received } ?: return@let null
                val receivedBytes = snapshot.unsigned("received_bytes") ?: return@let null
                val recoveredBytes = snapshot.unsigned("recovered_bytes") ?: return@let null
                val outOfOrder = snapshot.unsigned("out_of_order_packets") ?: return@let null
                val late = snapshot.unsigned("late_packets") ?: return@let null
                val recoveredBlocks = snapshot.unsigned("recovered_blocks") ?: return@let null
                val completedBlocks = snapshot.unsigned("completed_blocks") ?: return@let null
                val failedBlocks = snapshot.unsigned("failed_blocks") ?: return@let null
                val timedOutFrames = snapshot.unsigned("timed_out_frames") ?: return@let null
                val currentGap = snapshot.integer("current_gap")?.takeIf { it in 0..UInt.MAX_VALUE.toLong() }?.toUInt() ?: return@let null
                val longestGap = snapshot.integer("longest_gap")?.takeIf { it in 0..UInt.MAX_VALUE.toLong() }?.toUInt() ?: return@let null
                VideoReceiveDiagnostics(start, end, expected, received, missing, receivedBytes, recoveredBytes,
                    outOfOrder, late, recoveredBlocks, completedBlocks, failedBlocks, timedOutFrames, currentGap, longestGap)
            }
            val presentationTiming = (statistics?.get("presentation_timing") as? JsonObject)?.let { timing ->
                val start = timing.unsigned("window_start_us") ?: return@let null
                val end = timing.unsigned("window_end_us")?.takeIf { it > start } ?: return@let null
                val count = timing.unsigned("interval_count")?.takeIf { it > 0uL } ?: return@let null
                val p50 = timing.unsigned("p50_interval_us") ?: return@let null
                val p95 = timing.unsigned("p95_interval_us")?.takeIf { it >= p50 } ?: return@let null
                val p99 = timing.unsigned("p99_interval_us")?.takeIf { it >= p95 } ?: return@let null
                val maximum = timing.unsigned("max_interval_us")?.takeIf { it >= p99 } ?: return@let null
                val stalls = timing.unsigned("stall_over_100ms") ?: return@let null
                val gaps = timing.unsigned("source_frame_index_gaps") ?: return@let null
                PresentationTimingDiagnostics(start, end, count, p50, p95, p99, maximum, stalls, gaps)
            }
            val instance = r?.text("stream_instance")?.toULongOrNull()
            val sameStream = instance != null && previous?.instance == instance
            val bytes = r?.text("video_bytes")?.toULongOrNull()
            val time = r?.text("sample_monotonic_us")?.toULongOrNull()
            val duplicate = sameStream && time != null && previous?.timeUs == time && previous.bytes == bytes
            val rate = if (duplicate) previous?.measuredMbps else if (sameStream && previous?.fresh() == true &&
                bytes != null && time != null && previous.bytes != null && previous.timeUs != null &&
                bytes >= previous.bytes && time > previous.timeUs) {
                ((bytes - previous.bytes).toDouble() * 8.0 / (time - previous.timeUs).toDouble()).toFloat()
            } else null
            val width = r?.integer("width")?.takeIf { it in 1..32767 }
            val height = r?.integer("height")?.takeIf { it in 1..32767 }
            return MediaTelemetry(auth.sessionId, target, wire, display, transport, instance, bytes, time,
                if (duplicate) requireNotNull(previous).observedAt else now, rate,
                r?.integer("round_trip_ms")?.takeIf { it in 0..Int.MAX_VALUE }?.toInt(),
                r?.number("packet_loss_percent")?.takeIf { it.isFinite() && it in 0.0..100.0 }?.toFloat(),
                if (width != null && height != null) StreamResolution(width.toInt(), height.toInt()) else null,
                r?.flag("local_cursor") == true, receiveDiagnostics, presentationTiming)
        }
    }
}

internal fun MediaUiState.currentTelemetry() = telemetry?.takeIf { it.matches(this) && authorization?.role == MediaRole.Client }
