// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import io.github.chenming0v0.oreach.desktop.DesktopEnginePort
import io.github.chenming0v0.oreach.desktop.media.app.*
import io.github.chenming0v0.oreach.domain.MediaAuthorization
import io.github.chenming0v0.oreach.domain.MediaAuthorizationSource
import io.github.chenming0v0.oreach.domain.MediaRole
import io.github.chenming0v0.oreach.domain.MediaTarget
import io.github.chenming0v0.oreach.domain.StreamConfigurationPolicy
import io.github.chenming0v0.oreach.domain.StreamPreference
import io.github.chenming0v0.oreach.ffi.MediaRouteBinding
import io.github.chenming0v0.oreach.ffi.PlatformMediaRole
import kotlinx.serialization.json.*

internal interface SharedMediaBackend : MediaBackend {
    suspend fun takeover(authorization: MediaAuthorization): ULong
    suspend fun setVolume(authorizationId: ULong, target: MediaTarget, percent: Int)
    suspend fun startVirtualDisplay(authorizationId: ULong, width: UInt, height: UInt, hz: UInt): String
    suspend fun superScreenAvailable(): Boolean = false
    suspend fun startHeadlessSuperScreen(authorizationId: ULong): String = error("Windows 超级屏不可用")
}
internal class NativeSharedMediaBackend(private val engine: DesktopEnginePort) :
    SharedMediaBackend, MediaBackend by NativeMediaBackend(engine) {
    // Rust依据同Engine的真实route选择QUIC引用或Tailnet owner，不以DTO创建授权。
    override suspend fun takeover(authorization: MediaAuthorization): ULong = engine.mediaCall {
        it.mediaRouteTakeover(authorization.binding())
    }
    override suspend fun setVolume(authorizationId: ULong, target: MediaTarget, percent: Int) = engine.mediaCall {
        it.mediaSetVolume(authorizationId, target.mediaId, target.generation, percent)
    }
    override suspend fun startVirtualDisplay(authorizationId: ULong, width: UInt, height: UInt, hz: UInt): String = engine.mediaCall {
        it.mediaVirtualDisplayStart(authorizationId, width, height, hz)
    }
    override suspend fun superScreenAvailable(): Boolean = engine.mediaCall { it.mediaSuperScreenAvailable() }
    override suspend fun startHeadlessSuperScreen(authorizationId: ULong): String = engine.mediaCall { it.mediaSuperScreenStartHeadless(authorizationId) }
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
internal fun checkedHostOffer(offer: String, auth: MediaAuthorization): JsonObject = jsonObject(offer).also { value ->
    check(value["schema_version"] == JsonPrimitive(1) && value.text("session_id") == auth.sessionId &&
        value.number("generation") == auth.generation && value.text("role") == "host") { "可信画面offer上下文不匹配。" }
}
internal fun inputSupported(offer: String, auth: MediaAuthorization): Boolean {
    val input = checkedHostOffer(offer, auth).getValue("input").jsonObject
    return listOf("absolute_mouse", "mouse_buttons", "scroll", "raw_keyboard").all { input[it] == JsonPrimitive(true) }
}
internal fun stereoSupported(offer: String, auth: MediaAuthorization): Boolean {
    val audio = checkedHostOffer(offer, auth).getValue("audio").jsonObject
    return audio["system_capture"] == JsonPrimitive(true) &&
        audio.getValue("modes").jsonArray.contains(JsonPrimitive("stereo"))
}
internal fun clientOptions(preference: StreamPreference, audioEnabled: Boolean) =
    StreamConfigurationPolicy.options(preference, audioEnabled)
internal fun hostOptions(capabilities: JsonObject, displayId: String): String {
    val host = capabilities.getValue("host").jsonObject
    check(host["available"] == JsonPrimitive(true)) { "本机屏幕共享不可用。" }
    check(displayId.isNotBlank())
    val audio = host.getValue("audio").jsonObject
    val stereo = audio["system_capture"] == JsonPrimitive(true) &&
        audio.getValue("modes").jsonArray.contains(JsonPrimitive("stereo"))
    return buildJsonObject {
        put("display_id", displayId); put("capture_id", JsonNull); put("allow_input", true)
        put("audio", if (stereo) "stereo" else "muted")
    }.toString()
}
