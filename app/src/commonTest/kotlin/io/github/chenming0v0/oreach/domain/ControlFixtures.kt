// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal val CONTROL_LOCAL = "11".repeat(32)
internal val CONTROL_PEER = "22".repeat(32)
internal val CONTROL_ACCOUNT = "33".repeat(16)
internal val CONTROL_SESSION = "44".repeat(16)
internal val CONTROL_TOKEN = "a1_" + "A".repeat(43)
internal val CONTROL_INFO = """{"version":"0.2","protocol":"ornova/0.2","transport":"quic-v1","device_id":"$CONTROL_LOCAL","public_key":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","capabilities":{"direct_udp":true,"backend_api":true,"route_selection":true,"control_plane":true,"device_connect":true}}"""
internal val CONTROL_PROFILE = ServerProfile("home", "家里", "https://home.example")

internal fun controlProfileJson(profile: ServerProfile = CONTROL_PROFILE, account: String = CONTROL_ACCOUNT,
    username: String = "alice", sessions: JsonArray = JsonArray(emptyList()), listening: Long = 1120): String = buildJsonObject {
    put("profile_id", profile.id); put("origin", profile.url)
    put("source", if (profile.source == IdentitySource.Official) "official" else "self_hosted")
    put("server_instance_id", "55".repeat(16)); put("registered", true); put("expires_at", 5000)
    put("account", buildJsonObject { put("account_id", account); put("username", username) })
    put("device", buildJsonObject {
        put("device_id", CONTROL_LOCAL); put("display_name", "测试电脑"); put("platform", "windows")
        put("identity_key", buildJsonObject { put("algorithm", "Ed25519"); put("public_key", PEER_KEY_A) })
    })
    put("lease", buildJsonObject { put("lease_expires_at", 1090); put("heartbeat_after_seconds", 30) })
    put("listening_until", listening); put("polling_until", listening); put("sessions", sessions)
}.toString()

internal fun controlSessionJson(state: String = "pending", revision: Long = 1, grant: String = "diagnostic_echo"): JsonObject = buildJsonObject {
    put("session_id", CONTROL_SESSION); put("revision", revision); put("state", state); put("expires_at", 1060)
    put("created_at", 1000); put("wire_version", "ornova/0.2"); put("requested_grant", grant)
    fun peer(id: String) = buildJsonObject {
        put("device_id", id); put("identity_key", buildJsonObject { put("algorithm", "Ed25519"); put("public_key", PEER_KEY_A) })
    }
    put("initiator", peer(CONTROL_PEER)); put("target", peer(CONTROL_LOCAL))
}

internal fun controlAccount(sessions: JsonArray = JsonArray(emptyList())): AccountState {
    val profile = readControlProfile(CONTROL_PROFILE, parseObject(controlProfileJson(sessions = sessions)))
    return AccountState(profiles = listOf(CONTROL_PROFILE), selectedId = CONTROL_PROFILE.id,
        controls = mapOf(profile.profileId to profile), identities = listOf(LoginIdentity(profile.profileId, IdentitySource.SelfHosted,
            CONTROL_PROFILE.name, "alice", CONTROL_ACCOUNT, 1_000_000, 5000)), now = 1000)
}

internal fun realRouteJson(id: String = "opaque-engine-route", source: String = "self_hosted", expires: Long = 1_030_000): String =
    """{"target_device_id":"$CONTROL_PEER","generated_at":1000000,"routes":[{"route_id":"$id","target_device_id":"$CONTROL_PEER","profile_id":"home","source":"$source","name":"https://home.example","path":"direct-quic","available":true,"expires_at":$expires,"grant":"diagnostic_echo","latency":{"target":"server","target_id":"https://home.example","measurement_state":"success","rtt_ms":12.5,"measured_at":1000000}}]}"""

internal fun controlConnected(route: String = "opaque-engine-route") = """{"status":"connected","protocol":"ornova/0.2","transport":"quic-v1","peer_public_key":"$PEER_KEY_A","peer_device_id":"$CONTROL_PEER","session_id":"$CONTROL_SESSION","route_id":"$route","source":"self_hosted","profile_id":"home","path":"direct-quic"}"""

internal class ControlFixture : EnginePort {
    val calls = mutableListOf<Pair<String, JsonObject>>()
    val registered = mutableMapOf<String, JsonObject>()
    var controlOverride: (suspend (JsonObject) -> String?)? = null
    override suspend fun request(operation: String, payload: String): String {
        val request = parseObject(payload)
        calls += operation to request
        if (operation == "info") return CONTROL_INFO
        if (operation == "backend") return when (request.text("path")) {
            "/v0/auth/login" -> """{"access_token":"$CONTROL_TOKEN","token_type":"Bearer","expires_at":5000,"account":{"account_id":"$CONTROL_ACCOUNT","username":"alice"}}"""
            "/v0/account" -> """{"account_id":"$CONTROL_ACCOUNT","username":"alice"}"""
            "/v0/auth/logout" -> "{}"
            else -> error("unsupported")
        }
        if (operation == "control_plane") {
            controlOverride?.invoke(request)?.let { return it }
            val id = request.text("profile_id")
            return when (request.text("op")) {
                "register" -> {
                    val source = request["source"] as JsonObject
                    val profile = ServerProfile(source.requiredText("profile_id"), "测试服务器", source.requiredText("url"))
                    controlProfileJson(profile).also { registered[profile.id] = parseObject(it) }
                }
                "status" -> registered[id]?.toString() ?: error("unauthorized")
                "sessions" -> buildJsonObject { put("items", registered[id]?.get("sessions") ?: JsonArray(emptyList())) }.toString()
                "list" -> """{"items":[{"device_id":"$CONTROL_PEER","display_name":"伙伴电脑","platform":"windows","online":true,"accepting_sessions":true,"lease_expires_at":1090}]}"""
                "logout" -> { registered.remove(id); """{"logged_out":true,"remote_revocation":"pending"}""" }
                "revoke" -> { registered.remove(id); """{"revoked":true,"remote_revocation":"pending"}""" }
                else -> error("unsupported")
            }
        }
        error("unsupported")
    }
    override fun shutdown() = Unit
}
