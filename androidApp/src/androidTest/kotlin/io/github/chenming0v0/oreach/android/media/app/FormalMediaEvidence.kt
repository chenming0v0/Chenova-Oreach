// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import org.json.JSONObject
import java.io.File
import java.util.UUID

/** 仅测试读现场对象；反射不写入任何生产状态。 */
internal object FormalMediaEvidence {
    fun field(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name).let {
        it.isAccessible = true; it.get(owner)
    }
    fun context(ui: CloudMediaUi): JSONObject {
        val state = ui.app.media.state.value
        val auth = requireNotNull(state.authorization)
        return JSONObject().put("session_id", auth.sessionId).put("generation", state.generation.toString())
            .put("media_id", state.mediaId.toString()).put("profile_id", auth.profileId)
            .put("authorization_generation", auth.generation.toString()).put("peer_device_id", auth.peerDeviceId)
            .put("peer_public_key", auth.peerPublicKey).put("route_id", auth.routeId).put("role", if (state.host) "host" else "client")
    }
    fun inputFlag(ui: CloudMediaUi, view: io.github.chenming0v0.oreach.android.media.client.AndroidMediaView, name: String): Boolean {
        var value = false
        ui.instrumentation.runOnMainSync { value = field(view.input, name) as Boolean }
        return value
    }
    fun surface(ui: CloudMediaUi): Long = field(ui.app.media, "surface") as Long
    fun probe(ui: CloudMediaUi, attempt: String, pressed: Boolean): JSONObject {
        val id = UUID.randomUUID().toString()
        val request = context(ui).put("attempt", attempt).put("id", id).put("pressed", pressed)
        File(ui.directory, "formal-probe-request.json").writeText(request.toString())
        var response: JSONObject? = null
        ui.await("被控端实际按下状态=$pressed", 15_000) {
            response = runCatching { JSONObject(File(ui.directory, "formal-probe-response.json").readText()) }.getOrNull()
            response?.optString("attempt") == attempt && response?.optString("id") == id
        }
        return requireNotNull(response).also {
            check(it.getString("session_id") == request.getString("session_id"))
            check(it.getBoolean("pressed") == pressed && it.getBoolean("active"))
        }
    }
    fun pollHost(ui: CloudMediaUi, attempt: String) {
        val request = runCatching { JSONObject(File(ui.directory, "formal-probe-request.json").readText()) }.getOrNull() ?: return
        if (request.optString("attempt") != attempt) return
        val state = ui.app.media.state.value
        check(request.getString("session_id") == state.authorization?.sessionId)
        val bridge = requireNotNull(ui.app.media.captureForVerification())
        val input = requireNotNull(field(bridge, "input"))
        var pressed = false; var active = false
        ui.instrumentation.runOnMainSync {
            pressed = field(input, "pressed") as Boolean
            active = field(input, "active") as Boolean
        }
        if (pressed != request.getBoolean("pressed")) return
        val result = context(ui).put("attempt", attempt).put("id", request.getString("id"))
            .put("pressed", pressed).put("active", active).put("source", "AccessibilityInputBridge")
        File(ui.directory, "formal-probe-response.json").writeText(result.toString())
        File(ui.evidence, "formal-probe-$attempt-${request.getString("id")}.json").writeText(result.toString())
    }
}
