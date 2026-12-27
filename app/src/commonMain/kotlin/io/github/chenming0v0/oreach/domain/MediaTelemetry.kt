// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.JsonObject
import kotlin.time.TimeMark
import kotlin.time.Duration.Companion.seconds

data class MediaDisplayInfo(val id: String, val name: String, val width: Int, val height: Int,
    val scalePercent: Int, val virtual: Boolean)

/** 同一媒体目标的原生采样；字节增量计算码率，重复轮询不能延长样本有效期。 */
class MediaTelemetry internal constructor(
    private val sessionId: String, private val target: MediaTarget, private val wire: ULong,
    val display: MediaDisplayInfo?, val transport: String?,
    private val instance: ULong?, private val bytes: ULong?, private val timeUs: ULong?, private val observedAt: TimeMark,
    private val measuredMbps: Float?, private val measuredRtt: Int?, private val measuredLoss: Float?,
    val frameSize: StreamResolution?, val supportsLocalCursor: Boolean,
) {
    internal fun matches(state: MediaUiState) = state.authorization?.sessionId == sessionId &&
        state.authorization?.generation == target.generation && state.target == target && state.wireMediaId == wire
    private fun fresh() = observedAt.elapsedNow() < 3.seconds
    val bitrateMbps get() = measuredMbps?.takeIf { fresh() }
    val roundTripMs get() = measuredRtt?.takeIf { fresh() }
    val packetLossPercent get() = measuredLoss?.takeIf { fresh() }
    val resolution get() = frameSize?.takeIf { fresh() }?.let { "${it.width} × ${it.height}" }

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
            val r = (value["statistics"] as? JsonObject)?.get("reception") as? JsonObject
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
                r?.flag("local_cursor") == true)
        }
    }
}

internal fun MediaUiState.currentTelemetry() = telemetry?.takeIf { it.matches(this) && authorization?.role == MediaRole.Client }
