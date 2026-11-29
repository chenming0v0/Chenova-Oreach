// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import io.github.chenming0v0.oreach.desktop.DesktopEnginePort
import io.github.chenming0v0.oreach.desktop.media.app.*
import io.github.chenming0v0.oreach.domain.MediaAuthorization
import io.github.chenming0v0.oreach.domain.MediaAuthorizationSource
import io.github.chenming0v0.oreach.domain.MediaRole
import io.github.chenming0v0.oreach.domain.MediaTarget
import io.github.chenming0v0.oreach.ffi.MediaRouteBinding
import io.github.chenming0v0.oreach.ffi.PlatformMediaRole
import kotlinx.serialization.json.*

internal interface SharedMediaBackend : MediaBackend {
    suspend fun takeover(authorization: MediaAuthorization): ULong
}
internal class NativeSharedMediaBackend(private val engine: DesktopEnginePort) :
    SharedMediaBackend, MediaBackend by NativeMediaBackend(engine) {
    // Rust依据同Engine的真实route选择QUIC引用或Tailnet owner，不以DTO创建授权。
    override suspend fun takeover(authorization: MediaAuthorization): ULong = engine.mediaCall {
        it.mediaRouteTakeover(authorization.binding())
    }
}
internal fun MediaAuthorization.binding() = MediaRouteBinding(
    profileId, routeId, sessionId, peerDeviceId, peerPublicKey,
    if (role == MediaRole.Client) PlatformMediaRole.CLIENT else PlatformMediaRole.HOST,
    generation, "media_session",
).also {
    when (source) {
        MediaAuthorizationSource.Tailscale -> check(profileId.isEmpty() && peerPublicKey.isEmpty() && tailnet != null)
        MediaAuthorizationSource.ControlPlane -> check(profileId.isNotBlank() && peerPublicKey.isNotBlank() && tailnet == null)
    }
}
internal fun MediaTarget.payload() = buildJsonObject {
    put("schema_version", 1); put("media_id", JsonPrimitive(mediaId)); put("generation", JsonPrimitive(generation))
}.toString()
internal fun acceptedTarget(raw: String, auth: MediaAuthorization): MediaTarget {
    val value = jsonObject(raw)
    check(value["schema_version"] == JsonPrimitive(1)) { "媒体响应版本无效。" }
    fun number(key: String): ULong {
        val item = value.getValue(key).jsonPrimitive
        check(!item.isString)
        return item.content.toULong().also { check(it != 0uL) }
    }
    number("operation_id")
    return MediaTarget(number("media_id"), number("generation")).also {
        check(it.generation == auth.generation) { "媒体响应世代不匹配。" }
    }
}
internal fun checkedSnapshot(raw: String, auth: MediaAuthorization, target: MediaTarget): JsonObject {
    val value = jsonObject(raw)
    val context = value.getValue("context").jsonObject
    check(value["schema_version"] == JsonPrimitive(1) &&
        context.number("media_id") == target.mediaId && context.number("generation") == target.generation &&
        context.text("session_id") == auth.sessionId &&
        value.text("role") == if (auth.role == MediaRole.Client) "client" else "host") { "媒体快照上下文不匹配。" }
    return value
}
/** 能力来自同manager的可信offer；对端未授权键鼠时保持禁用。 */
internal fun inputSupported(offer: String, auth: MediaAuthorization): Boolean {
    val value = jsonObject(offer)
    check(value["schema_version"] == JsonPrimitive(1) && value.text("session_id") == auth.sessionId &&
        value.number("generation") == auth.generation && value.text("role") == "host") { "可信画面offer上下文不匹配。" }
    val input = value.getValue("input").jsonObject
    return listOf("absolute_mouse", "mouse_buttons", "scroll", "raw_keyboard").all { input[it] == JsonPrimitive(true) }
}
internal fun clientOptions() = """{"width":1280,"height":720,"fps":30,"bitrate_kbps":8000,"codec":"h264","bit_depth":8,"hdr":false,"packet_size":1024,"audio":"muted"}"""
internal fun hostOptions(capabilities: JsonObject): String {
    val host = capabilities.getValue("host").jsonObject
    check(host["available"] == JsonPrimitive(true)) { "本机屏幕共享不可用。" }
    val display = host.getValue("displays").jsonArray.firstOrNull()?.jsonObject ?: error("没有可共享的显示器。")
    val displayId = requireNotNull(display.text("display_id")).also { check(it.isNotBlank()) }
    return buildJsonObject {
        put("display_id", displayId); put("capture_id", JsonNull); put("allow_input", true); put("audio", "muted")
    }.toString()
}
