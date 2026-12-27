// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.TimeMark
import kotlin.time.TimeSource

enum class MediaPhase(val label: String) {
    Idle("尚未发起远控"), Authorized("媒体授权已建立"), AwaitingPermission("等待系统权限 / 画面挂载"),
    PreparingHost("正在准备屏幕共享"), Pairing("正在验证媒体证书"), Negotiating("正在协商媒体"),
    WaitingForFrame("等待第一帧画面"), Streaming("已连接 · 正在播放远程画面"), HostActive("伙伴正在控制本机"),
    Stopping("正在停止并回收资源"), Closed("远控已停止"),
}

data class MediaUiState(
    val authorization: MediaAuthorization? = null, val target: MediaTarget? = null, val operationId: ULong? = null,
    val phase: MediaPhase = MediaPhase.Idle, val firstFrame: Boolean = false, val framesPresented: ULong = 0u,
    val audioFramesPlayed: ULong = 0u, val paired: Boolean = false, val stopping: Boolean = false,
    val viewOnly: Boolean = false,
    val stopBusy: Boolean = false, val wireMediaId: ULong? = null, val notice: Notice? = null, val platform: MediaPlatformState = MediaPlatformState(),
    internal val presentedFrameRate: PresentedFrameRate? = null,
    internal val telemetry: MediaTelemetry? = null,
    val streamConfiguration: StreamConfigurationState = StreamConfigurationState(),
) {
    val retainsResources: Boolean get() = authorization != null
    val canPresent: Boolean get() = phase == MediaPhase.Streaming && firstFrame && !stopping && notice == null && authorization?.role == MediaRole.Client
    val canControl: Boolean get() = !viewOnly && canPresent
    val receivedFrameSize get() = currentTelemetry()?.frameSize
    val supportsLocalCursor get() = currentTelemetry()?.supportsLocalCursor == true
}

internal fun JsonObject.mediaNumber(key: String, nonzero: Boolean = false): ULong {
    val value = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toULongOrNull()
        ?: throw InputFailure("invalid_response")
    if (nonzero && value == 0uL) throw InputFailure("invalid_response")
    return value
}
internal fun JsonObject.mediaVersion() { if (integer("schema_version") != 1L) throw InputFailure("invalid_response") }
internal fun MediaTarget.payload(): JsonObject = buildJsonObject {
    put("schema_version", 1); put("media_id", JsonPrimitive(mediaId)); put("generation", JsonPrimitive(generation))
}

internal fun readMediaAuthorization(json: JsonObject): MediaAuthorization {
    if (json.requiredText("status") != "media_authorized" || json.requiredText("grant") != SessionPurpose.RemoteControl.wire ||
        json["media_ready"] != JsonPrimitive(false) || json.requiredText("protocol") != "ornova/0.2" ||
        json.requiredText("transport") != "quic-v1" || json.requiredText("control_session_id") != json.requiredText("session_id"))
        throw InputFailure("invalid_response")
    if (json.text("source") !in listOf("official", "self_hosted")) throw InputFailure("source_mismatch")
    return MediaAuthorization(json.requiredText("route_id"), json.requiredText("profile_id"), json.requiredText("session_id"),
        json.requiredText("peer_device_id"), requirePeerPublicKey(json.requiredText("peer_public_key")),
        when (json.requiredText("role")) { "client" -> MediaRole.Client; "host" -> MediaRole.Host; else -> throw InputFailure("invalid_response") },
        json.mediaNumber("generation", true), json.integer("expires_at") ?: throw InputFailure("invalid_response"))
}

internal fun MediaUiState.acceptOperation(value: JsonObject): MediaUiState {
    value.mediaVersion()
    val next = MediaTarget(value.mediaNumber("media_id", true), value.mediaNumber("generation", true))
    if (next.generation != authorization?.generation || (target != null && target != next)) throw InputFailure("source_mismatch")
    return copy(target = next, operationId = value.mediaNumber("operation_id", true))
}

internal fun MediaUiState.requireContext(value: JsonObject) {
    if (value.mediaNumber("media_id", true) != target?.mediaId || value.mediaNumber("generation", true) != target?.generation ||
        value.requiredText("session_id") != authorization?.sessionId) throw InputFailure("source_mismatch")
    val wire = value.mediaNumber("wire_media_id", true)
    if (wireMediaId != null && wireMediaId != wire) throw InputFailure("source_mismatch")
}

internal fun mediaPhase(value: String): MediaPhase = when (value) {
    "idle" -> MediaPhase.Idle; "awaiting_permission" -> MediaPhase.AwaitingPermission; "preparing_host" -> MediaPhase.PreparingHost
    "pairing" -> MediaPhase.Pairing; "negotiating" -> MediaPhase.Negotiating; "waiting_for_frame" -> MediaPhase.WaitingForFrame
    "streaming" -> MediaPhase.Streaming; "host_active" -> MediaPhase.HostActive; "stopping" -> MediaPhase.Stopping; "closed" -> MediaPhase.Closed
    else -> throw InputFailure("invalid_response")
}

internal fun MediaUiState.snapshot(value: JsonObject, observedAt: TimeMark = TimeSource.Monotonic.markNow()): MediaUiState {
    value.mediaVersion()
    val context = value["context"] as? JsonObject ?: throw InputFailure("invalid_response")
    requireContext(context)
    if (value.text("role") != (if (authorization?.role == MediaRole.Client) "client" else "host")) throw InputFailure("source_mismatch")
    val stats = value["statistics"] as? JsonObject ?: throw InputFailure("invalid_response")
    val frames = stats.mediaNumber("frames_presented")
    val presented = firstFrame || (frames > 0uL && stats.text("last_presented_monotonic_us")?.toULongOrNull() != null)
    val reported = mediaPhase(value.requiredText("phase"))
    if ((reported == MediaPhase.Streaming && authorization?.role != MediaRole.Client) ||
        (reported == MediaPhase.HostActive && authorization?.role != MediaRole.Host)) throw InputFailure("invalid_response")
    val phase = if (reported == MediaPhase.Streaming && !presented) MediaPhase.WaitingForFrame else reported
    val failure = value["error"] as? JsonObject
    val next = copy(phase = if (stopping && phase != MediaPhase.Closed) MediaPhase.Stopping else phase,
        wireMediaId = context.mediaNumber("wire_media_id", true),
        firstFrame = presented, framesPresented = frames, audioFramesPlayed = stats.mediaNumber("audio_frames_played"),
        notice = notice ?: failure?.text("code")?.let(::noticeForCode))
    return next.copy(presentedFrameRate = next.samplePresentationRate(stats, observedAt),
        telemetry = MediaTelemetry.sample(next, value, observedAt))
}

/** 首帧只能来自manager呈现事件或包含实际呈现计数与时钟的快照。 */
internal fun MediaUiState.event(value: JsonObject): MediaUiState {
    value.mediaVersion()
    val context = value["context"] as? JsonObject ?: throw InputFailure("invalid_response")
    if (context.mediaNumber("media_id", true) != target?.mediaId || context.mediaNumber("generation", true) != target?.generation) return this
    requireContext(context)
    if (phase in listOf(MediaPhase.Closed, MediaPhase.Stopping) || stopping) return this
    val event = value["event"] as? JsonObject ?: throw InputFailure("invalid_response")
    return when (event.requiredText("kind")) {
        "first_frame_presented" -> {
            if (authorization?.role != MediaRole.Client) throw InputFailure("invalid_response")
            event.mediaNumber("frame_index"); event.mediaNumber("pts_us"); event.mediaNumber("monotonic_us")
            copy(firstFrame = true, phase = MediaPhase.Streaming, framesPresented = framesPresented.coerceAtLeast(1uL))
        }
        "pairing_completed" -> copy(paired = event.flag("success"))
        "error" -> copy(notice = (event["error"] as? JsonObject)?.text("code")?.let(::noticeForCode) ?: noticeForCode("invalid_response"))
        else -> this
    }
}
