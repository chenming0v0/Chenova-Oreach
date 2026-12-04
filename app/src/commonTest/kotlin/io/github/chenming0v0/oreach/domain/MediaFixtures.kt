// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.*

internal fun mediaAuthorized(role: String = "client"): String = buildJsonObject {
    parseObject(controlConnected()).forEach { (key, value) -> put(key, value) }
    put("status", "media_authorized"); put("control_session_id", CONTROL_SESSION); put("grant", "media_session")
    put("media_ready", false); put("role", role); put("generation", 1); put("expires_at", 1060)
}.toString()
internal val MEDIA_AUTH get() = readMediaAuthorization(parseObject(mediaAuthorized()))
internal const val MEDIA_ACCEPTED = """{"schema_version":1,"operation_id":8,"media_id":7,"generation":1}"""
internal fun mediaContext(session: String = CONTROL_SESSION, id: ULong = 7u) = buildJsonObject {
    put("session_id", session); put("media_id", JsonPrimitive(id)); put("wire_media_id", 9); put("generation", 1)
}
internal fun mediaSnapshot(phase: String = "waiting_for_frame", frames: ULong = 0u, clock: ULong? = null, role: String = "client") = buildJsonObject {
    put("schema_version", 1); put("context", mediaContext()); put("role", role); put("phase", phase); put("last_seq", 0)
    put("route", JsonNull); put("selected_app", JsonNull); put("error", JsonNull)
    put("operation", buildJsonObject {
        put("operation_id", 8); put("media_id", 7); put("generation", 1)
        put("kind", if (phase == "closed") "stop" else "client_start"); put("state", "succeeded"); put("error", JsonNull)
    })
    put("statistics", buildJsonObject {
        listOf("frames_received", "frames_decoded", "audio_packets_received", "audio_frames_decoded", "audio_frames_played", "audio_frames_captured",
            "video_packets_dropped", "oversize_datagrams", "video_queue_age_us").forEach { put(it, 0) }
        put("frames_presented", JsonPrimitive(frames)); put("last_presented_pts_us", clock?.let { JsonPrimitive(it) } ?: JsonNull)
        put("last_presented_monotonic_us", clock?.let { JsonPrimitive(it) } ?: JsonNull)
        put("decoder_name", JsonNull); put("encoder_name", JsonNull); put("audio_source", JsonNull)
    })
}
internal fun mediaEvent(kind: String, session: String = CONTROL_SESSION, id: ULong = 7u) = buildJsonObject {
    put("schema_version", 1); put("seq", 1); put("context", mediaContext(session, id)); put("operation_id", JsonNull)
    put("event", buildJsonObject {
        put("kind", kind)
        if (kind == "first_frame_presented") { put("frame_index", 0); put("pts_us", 0); put("monotonic_us", 1) }
    })
}

internal class MediaTestEngine : EnginePort {
    val calls = mutableListOf<Pair<String, JsonObject>>()
    var status = """{"status":"idle"}"""
    var connected = mediaAuthorized()
    var acceptReply: String? = null
    var connectWait: CompletableDeferred<Unit>? = null
    var snapshot = mediaSnapshot()
    var stopBusy = false
    var events = """{"schema_version":1,"events":[],"oldest_seq":0,"latest_seq":0,"next_after_seq":0,"gap":false}"""
    override suspend fun request(operation: String, payload: String): String {
        val request = parseObject(payload); calls += operation to request
        return when (operation) {
            "info" -> CONTROL_INFO
            "status" -> status
            "routes" -> realRouteJson().replace("diagnostic_echo", "media_session")
            "connect" -> { connectWait?.await(); connected.also { status = it } }
            "disconnect" -> { connectWait?.complete(Unit); """{"status":"idle"}""".also { status = it } }
            "control_plane" -> acceptReply ?: controlSessionJson("accepted", 2, request.text("expected_grant") ?: "diagnostic_echo").toString()
            "media.snapshot" -> snapshot.toString()
            "media.events" -> {
                val max = request.integer("max") ?: 0
                if (max !in 1L..64L) throw InputFailure("invalid_input")
                events
            }
            "media.stop" -> { if (stopBusy) error("busy"); snapshot = mediaSnapshot("closed", role = snapshot.text("role") ?: "client"); MEDIA_ACCEPTED }
            else -> error("unsupported")
        }
    }
    override fun shutdown() = Unit
}

internal class MediaTestPort : MediaPlatformPort {
    override val state = MutableStateFlow(MediaPlatformState(clientAvailable = true, hostAvailable = true))
    var startWait: CompletableDeferred<Unit>? = null
    val starts = mutableListOf<MediaAuthorization>()
    var interrupts = 0
    var releases = 0
    var releaseBusy = false
    var detached = false
    override suspend fun start(authorization: MediaAuthorization): String { starts += authorization; startWait?.await(); return MEDIA_ACCEPTED }
    override suspend fun interrupt(authorization: MediaAuthorization) { interrupts++; startWait?.complete(Unit) }
    override suspend fun release(authorization: MediaAuthorization) { releases++; if (releaseBusy) error("busy") }
    override fun onUiDetached(authorization: MediaAuthorization?) { detached = true }
    override suspend fun setVolume(target: MediaTarget, percent: Int) { state.value = state.value.copy(volume = percent) }
    override suspend fun setInputEnabled(target: MediaTarget, enabled: Boolean) { state.value = state.value.copy(inputEnabled = enabled) }
    override suspend fun setFullscreen(target: MediaTarget, enabled: Boolean) { state.value = state.value.copy(fullscreen = enabled) }
}
