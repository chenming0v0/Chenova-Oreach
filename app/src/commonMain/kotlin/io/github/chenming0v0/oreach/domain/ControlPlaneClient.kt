// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun ServerProfile.controlSource(): JsonObject = buildJsonObject {
    put("profile_id", id); put("url", url)
    if (fingerprint.isNotEmpty()) put("fingerprint", fingerprint)
    if (certificatePem.isNotEmpty()) put("certificate_pem", certificatePem)
}

internal class ControlPlaneClient(private val engine: EnginePort) {
    suspend fun request(op: String, profileId: String, fields: JsonObjectBuilder.() -> Unit = {}): JsonObject =
        parseObject(engine.request("control_plane", buildJsonObject {
            put("op", op); put("profile_id", profileId); fields()
        }.toString()))

    suspend fun register(profile: ServerProfile, token: String, device: LocalDevice, sameAccountHost: Boolean): ControlProfile {
        device.checked()
        val info = readInfo(parseObject(engine.request("info")))
        val value = parseObject(engine.request("control_plane", buildJsonObject {
            put("op", "register"); put("source", profile.controlSource()); put("token", token)
            put("display_name", device.name); put("platform", device.platform)
            if (sameAccountHost) put("same_account_host", true)
        }.toString()))
        return readControlProfile(profile, value).also {
            if (it.deviceId != info.deviceId) throw InputFailure("identity_changed")
        }
    }

    suspend fun status(profile: ServerProfile) = readControlProfile(profile, request("status", profile.id))
}

internal fun approvalPayload(session: ControlSession, key: String): JsonObject = buildJsonObject {
    put("op", "accept"); put("profile_id", session.profileId); put("session_id", session.id)
    put("expected_revision", session.revision); put("expected_peer_public_key", session.initiator.publicKey)
    put("expected_grant", session.grant)
    put("user_confirmed", true); put("idempotency_key", key); put("bind_addr", "0.0.0.0:0")
}
