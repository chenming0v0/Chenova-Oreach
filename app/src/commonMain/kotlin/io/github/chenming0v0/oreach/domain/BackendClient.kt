// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class BackendClient(private val engine: EnginePort) {
    suspend fun request(
        profile: ServerProfile, method: String, path: String,
        body: JsonObject? = null, token: String? = null, persistentSession: Boolean = false,
    ): JsonObject {
        val raw = engine.request("backend", buildJsonObject {
            put("url", profile.url); put("method", method); put("path", path)
            if (profile.pinned) put("fingerprint", profile.fingerprint)
            if (profile.certificatePem.isNotEmpty()) put("certificate_pem", profile.certificatePem)
            if (body != null) put("body", body)
            if (token != null) put("token", token)
            if (persistentSession && profile.source == IdentitySource.Official) put("persistent_session", true)
        }.toString())
        val response = if (raw.isBlank() && path in setOf("/v0/auth/logout", "/v0/auth/revoke")) buildJsonObject {} else parseObject(raw)
        if (response["error"] != null) {
            val code = (response["error"] as? JsonObject)?.text("code") ?: response.text("code") ?: "unavailable"
            throw InputFailure(code.lowercase())
        }
        return response
    }
}
