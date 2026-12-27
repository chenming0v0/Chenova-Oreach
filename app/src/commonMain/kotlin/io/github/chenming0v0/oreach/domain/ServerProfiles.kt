// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.SecretStore
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 服务器档案只含公开配置；令牌和账号密码分别保存在平台加密 SecretStore。 */
data class ServerProfile(
    val id: String,
    val name: String,
    val url: String,
    val fingerprint: String = "",
    val certificatePem: String = "",
    val source: IdentitySource = IdentitySource.SelfHosted,
) {
    val tokenKey: String get() = "profile-$id"
    val passwordKey: String get() = "profile-$id-password"
    val pinned: Boolean get() = fingerprint.isNotEmpty()
}

internal fun normalizeOrigin(input: String): String {
    val match = Regex("""^https://(\[[0-9a-fA-F:]+]|[A-Za-z0-9.-]+)(?::([0-9]{1,5}))?/?$""",
        RegexOption.IGNORE_CASE).matchEntire(input.trim()) ?: throw InputFailure("invalid_input")
    val host = match.groupValues[1].lowercase()
    if (host.isBlank() || host == "." || host.contains("..")) throw InputFailure("invalid_input")
    val port = match.groupValues[2].takeIf { it.isNotEmpty() }?.toInt()
    if (port != null && port !in 1..65535) throw InputFailure("invalid_input")
    return "https://$host" + if (port != null && port != 443) ":$port" else ""
}

internal fun normalizeFingerprint(input: String): String {
    val value = input.trim().replace(":", "").lowercase()
    if (value.isNotEmpty() && !Regex("[0-9a-f]{64}").matches(value)) throw InputFailure("invalid_input")
    return value
}

internal class ProfileRepository(private val secrets: SecretStore) {
    fun load(): List<ServerProfile> {
        val raw = secrets.read("server-profiles") ?: return emptyList()
        val array = parseObject(raw)["profiles"] as? JsonArray ?: throw InputFailure("invalid_response")
        return array.map { item ->
            val obj = item as? JsonObject ?: throw InputFailure("invalid_response")
            ServerProfile(
                obj.requiredText("id"), obj.requiredText("name"), normalizeOrigin(obj.requiredText("url")),
                normalizeFingerprint(obj.text("fingerprint").orEmpty()), obj.text("certificate_pem").orEmpty(),
                IdentitySource.entries.firstOrNull { it.name == obj.text("source") && it != IdentitySource.Tailscale } ?: IdentitySource.SelfHosted,
            )
        }
    }

    fun save(profiles: List<ServerProfile>) {
        secrets.write("server-profiles", buildJsonObject {
            put("profiles", JsonArray(profiles.map { p -> buildJsonObject {
                put("id", p.id); put("name", p.name); put("url", p.url)
                put("source", p.source.name)
                put("fingerprint", p.fingerprint); put("certificate_pem", p.certificatePem)
            } }))
        }.toString())
    }

    fun newId(): String {
        val next = (secrets.read("profile-sequence")?.toLongOrNull() ?: 0L) + 1
        secrets.write("profile-sequence", next.toString())
        return next.toString()
    }

    fun pinnedIdentity(): String? = secrets.read("display-identity")?.takeIf { it.isNotEmpty() }
    fun pinIdentity(id: String?) {
        if (id == null) secrets.delete("display-identity") else secrets.write("display-identity", id)
    }
    fun loginTime(profile: ServerProfile): Long = secrets.read("login-time-${profile.id}")?.toLongOrNull() ?: 0L
    fun saveLoginTime(profile: ServerProfile, time: Long) = secrets.write("login-time-${profile.id}", time.toString())
    fun expiry(profile: ServerProfile): Long? = secrets.read("expiry-${profile.id}")?.toLongOrNull()
    fun saveExpiry(profile: ServerProfile, expiry: Long) = secrets.write("expiry-${profile.id}", expiry.toString())

    fun registrationPaused(profile: ServerProfile): Boolean = secrets.read("registration-paused-${profile.id}") == "true"
    fun pauseRegistration(profile: ServerProfile, paused: Boolean) {
        if (paused) secrets.write("registration-paused-${profile.id}", "true") else secrets.delete("registration-paused-${profile.id}")
    }

    fun selected(): String? = secrets.read("selected-profile")
    fun select(id: String) = secrets.write("selected-profile", id)
    fun session(profile: ServerProfile) = readSession(secrets, profile)
    fun token(profile: ServerProfile): String? = session(profile)?.access
    fun saveToken(profile: ServerProfile, token: String) = secrets.write(profile.tokenKey, token)
    fun password(profile: ServerProfile): String? = secrets.read(profile.passwordKey)
    fun savePassword(profile: ServerProfile, password: String) = secrets.write(profile.passwordKey, password)
    fun clearPassword(profile: ServerProfile) = secrets.delete(profile.passwordKey)
    fun clearToken(profile: ServerProfile) {
        secrets.delete(profile.tokenKey)
        clearPassword(profile)
        secrets.delete("expiry-${profile.id}")
        secrets.delete("login-time-${profile.id}")
    }
}
