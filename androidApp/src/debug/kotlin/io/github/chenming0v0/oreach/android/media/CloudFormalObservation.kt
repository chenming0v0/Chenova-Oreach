// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import io.github.chenming0v0.oreach.domain.MediaUiState
import io.github.chenming0v0.oreach.ui.session.RemoteSurfaceOptions
import org.json.JSONArray
import org.json.JSONObject

/** debug只读观测：记录实际组合及传给生产内容槽的选项，不创建授权或代替动作。 */
class CloudFormalObservation {
    private var composed = false
    private val samples = JSONArray()
    private var last = ""
    private val operations = JSONArray()
    @Synchronized fun engineResult(operation: String, request: JSONObject, response: String) {
        // 仅保留公开的路线/动作标识，禁止保存响应凭证、账号或地址。
        if (operation == "routes") {
            val result = JSONObject(response)
            val routes = result.getJSONArray("routes")
            val available = JSONArray()
            for (index in 0 until routes.length()) {
                val route = routes.getJSONObject(index)
                if (route.optBoolean("available")) available.put(JSONObject().put("route_id", route.getString("route_id"))
                    .put("profile_id", route.optString("profile_id")).put("target_device_id", route.getString("target_device_id"))
                    .put("grant", route.optString("grant")))
            }
            operations.put(JSONObject().put("operation", "routes").put("target_device_id", result.getString("target_device_id")).put("available", available))
        } else if (operation == "connect") {
            operations.put(JSONObject().put("operation", "connect"))
        } else if (operation == "control_plane" && request.optString("op") == "join_same_account") {
            operations.put(JSONObject().put("operation", "join_same_account")
                .put("session_id", JSONObject(response).getString("session_id")))
        }
    }
    @Synchronized fun rootComposed() { composed = true }
    @Synchronized fun surface(state: MediaUiState, options: RemoteSurfaceOptions) {
        val auth = state.authorization ?: return
        val value = JSONObject().put("session_id", auth.sessionId).put("generation", auth.generation.toString())
            .put("media_id", state.target?.mediaId?.toString()).put("native_input", options.nativePointerEnabled)
            .put("stopping", state.stopping).put("phase", state.phase.name)
        if (value.toString() != last) { last = value.toString(); samples.put(value) }
    }
    @Synchronized fun snapshot(): JSONObject = JSONObject().put("root", "PhoneApp")
        .put("root_composed", composed).put("surface_path", "PhoneApp/UiPhoneRemoteMount/PhoneRemoteScreen/AndroidMediaContent")
        .put("surface_options", JSONArray(samples.toString())).put("operations", JSONArray(operations.toString()))
}
