// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.SecretStore
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.random.Random

/** 平台可注入实际名称与系统；没有注入时由用户明确填写。 */
data class LocalDevice(val name: String, val platform: String) {
    fun checked(): LocalDevice {
        if (name.isBlank() || name.length > 64 || name.encodeToByteArray().size > 128 || platform !in listOf("windows", "android"))
            throw InputFailure("device_configuration")
        return copy(name = name.trim())
    }
}

internal class LocalDeviceRepository(private val secrets: SecretStore) {
    fun load(): LocalDevice? = secrets.read("control-local-device")?.let {
        val value = parseObject(it)
        LocalDevice(value.requiredText("display_name"), value.requiredText("platform")).checked()
    }
    fun save(device: LocalDevice) = secrets.write("control-local-device", buildJsonObject {
        put("display_name", device.name); put("platform", device.platform)
    }.toString())
}

internal fun validCustomCode(code: String) = code.matches(Regex("[A-Za-z0-9]{8,16}")) &&
    code.any { it.isDigit() } && code.any { it.isLetter() }

internal fun validAssistCode(code: String) = validCustomCode(code) || code.matches(Regex("[A-Z0-9]{10}"))

class AssistCode(val code: String, val expiresAt: Long, val assistId: String? = null,
    val custom: String? = null, val customOnly: Boolean = false) {
    fun invitation(): String = "使用 网易UU远程 即可对我发起远程协助\n设备ID：$assistId\n设备验证码：$code"
}

data class SessionPeer(val deviceId: String, val publicKey: String)

data class ControlSession(
    val profileId: String, val id: String, val revision: Long, val state: String,
    val initiator: SessionPeer, val target: SessionPeer, val grant: String,
    val wireVersion: String, val expiresAt: Long, val closeReason: String? = null, val assisted: Boolean = false,
) {
    fun activeAt(nowSeconds: Long) = state in listOf("pending", "accepted") && expiresAt > nowSeconds
    val stateLabel: String get() = when (state) {
        "pending", "accepted" -> "正在连接"; "rejected" -> "已拒绝"
        "closed" -> "已关闭"; "expired" -> "已过期"; else -> state
    }
}

data class ControlProfile(
    val profileId: String, val source: IdentitySource, val origin: String, val instanceId: String,
    val accountId: String, val deviceId: String, val registered: Boolean, val expiresAt: Long,
    val listeningUntil: Long, val pollingUntil: Long, val leaseExpiresAt: Long,
    val sessions: List<ControlSession>, val notice: Notice? = null,
    val verificationCode: String? = null,
) {
    fun usableAt(nowSeconds: Long) = registered && expiresAt > nowSeconds && notice?.code !in listOf("unauthorized", "permission_denied", "identity_changed", "source_mismatch", "official_not_configured")
    fun listeningAt(nowSeconds: Long) = usableAt(nowSeconds) && listeningUntil > nowSeconds && leaseExpiresAt > nowSeconds
    fun requireSession(session: ControlSession, nowSeconds: Long, decision: Boolean = false) {
        if (!usableAt(nowSeconds) || profileId != session.profileId || sessions.none { it == session } ||
            !session.activeAt(nowSeconds)) throw InputFailure("state_conflict")
        if (deviceId != session.initiator.deviceId && deviceId != session.target.deviceId) throw InputFailure("permission_denied")
        if (decision && (session.state != "pending" || session.target.deviceId != deviceId)) throw InputFailure("state_conflict")
    }
}

internal fun readControlSession(profileId: String, value: JsonObject): ControlSession {
    fun peer(key: String): SessionPeer {
        val item = value[key] as? JsonObject ?: throw InputFailure("invalid_response")
        val identity = item["identity_key"] as? JsonObject ?: throw InputFailure("invalid_response")
        if (identity.requiredText("algorithm") != "Ed25519") throw InputFailure("invalid_response")
        return SessionPeer(item.requiredText("device_id"), requirePeerPublicKey(identity.requiredText("public_key")))
    }
    val state = value.requiredText("state")
    if (state !in listOf("pending", "accepted", "rejected", "closed", "expired")) throw InputFailure("invalid_response")
    return ControlSession(profileId, value.requiredText("session_id"), value.integer("revision")?.takeIf { it > 0 }
        ?: throw InputFailure("invalid_response"), state, peer("initiator"), peer("target"), value.requiredText("requested_grant"),
        value.requiredText("wire_version"), value.integer("expires_at") ?: throw InputFailure("invalid_response"), value.text("close_reason"),
        value.text("assist_challenge_id") != null)
}

internal fun readSessions(profileId: String, items: JsonArray): List<ControlSession> = items.map {
    readControlSession(profileId, it as? JsonObject ?: throw InputFailure("invalid_response"))
}

internal fun readControlProfile(profile: ServerProfile, value: JsonObject): ControlProfile {
    val source = when (value.requiredText("source")) {
        "official" -> IdentitySource.Official; "self_hosted" -> IdentitySource.SelfHosted
        else -> throw InputFailure("invalid_response")
    }
    if (value.requiredText("profile_id") != profile.id || value.requiredText("origin") != profile.url)
        throw InputFailure("source_mismatch")
    if (source != profile.source) throw InputFailure(if (profile.source == IdentitySource.Official) "official_not_configured" else "source_mismatch")
    val account = value["account"] as? JsonObject ?: throw InputFailure("invalid_response")
    val device = value["device"] as? JsonObject ?: throw InputFailure("invalid_response")
    val sessions = readSessions(profile.id, value["sessions"] as? JsonArray ?: throw InputFailure("invalid_response"))
    val deviceId = device.requiredText("device_id")
    if (sessions.any { it.initiator.deviceId != deviceId && it.target.deviceId != deviceId }) throw InputFailure("invalid_response")
    return ControlProfile(profile.id, source, profile.url, value.requiredText("server_instance_id"), account.requiredText("account_id"),
        deviceId, value.flag("registered"), value.integer("expires_at") ?: throw InputFailure("invalid_response"),
        value.integer("listening_until") ?: throw InputFailure("invalid_response"), value.integer("polling_until") ?: throw InputFailure("invalid_response"),
        (value["lease"] as? JsonObject)?.integer("lease_expires_at") ?: 0, sessions,
        (value["error"] as? JsonObject)?.text("code")?.let(::noticeForCode), device.text("verification_code")?.takeIf { it.matches(Regex("[A-Z0-9]{10}")) })
}

/** 幂等键只用于请求去重，不作为令牌、路线 ID 或身份凭据。 */
internal fun decisionKey(): String = Random.nextBytes(16).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
    .let { if (it.all { ch -> ch == '0' }) "1" + it.drop(1) else it }
