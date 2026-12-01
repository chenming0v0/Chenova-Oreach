// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import org.json.JSONObject
import io.github.chenming0v0.oreach.android.media.client.ClientInputMapper

data class MediaUiState(
    val authorization: io.github.chenming0v0.oreach.domain.MediaAuthorization? = null,
    val phase: String = "idle",
    val host: Boolean = false,
    val invitation: String = "",
    val identity: String = "",
    val peer: String = "",
    val detail: String = "确认对端身份后开始；首次连接会执行真实 GameStream 配对。",
    val captureId: Long = 0,
    val mediaId: Long = 0,
    val generation: Long = 0,
    val presented: Long = 0,
    val audioPlayed: Long = 0,
    val audioCaptured: Long = 0,
    val audioSource: String = "none",
    val codec: String = "",
    val snapshot: String = "",
    val failure: String? = null,
    val remoteWidth: Int? = null,
    val remoteHeight: Int? = null,
    val input: ClientInputMapper.Capabilities = ClientInputMapper.Capabilities(false, false, false, false, false, false, false),
) {
    val active get() = phase !in setOf("idle", "closed", "failed", "permission_denied")
}

internal fun target(id: Long, generation: Long) = JSONObject().put("schema_version", 1)
    .put("media_id", id).put("generation", generation).toString()
internal fun hostOptions(capture: Long, audio: Boolean, input: Boolean) = JSONObject()
    .put("display_id", "android-default").put("capture_id", capture)
    .put("audio", if (audio) "stereo" else "muted").put("allow_input", input).toString()
internal fun streamOptions(audio: Boolean) = JSONObject().put("width", 1280).put("height", 720).put("fps", 30)
    .put("bitrate_kbps", 8000).put("codec", "h264").put("bit_depth", 8).put("hdr", false)
    .put("audio", if (audio) "stereo" else "muted").put("packet_size", 1024).toString()
internal fun inputCapabilities(offer: JSONObject): ClientInputMapper.Capabilities {
    val input = offer.getJSONObject("input")
    return ClientInputMapper.Capabilities(input.getBoolean("absolute_mouse"), input.getBoolean("relative_mouse"),
        input.getBoolean("mouse_buttons"), input.getBoolean("scroll"), input.getBoolean("raw_keyboard"),
        input.getBoolean("text"), input.getBoolean("touch"), input.getBoolean("global_back"), input.getBoolean("global_home"))
}
