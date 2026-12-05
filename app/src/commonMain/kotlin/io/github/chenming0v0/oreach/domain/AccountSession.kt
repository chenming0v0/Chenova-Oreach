// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.SecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 整个官方会话一次写入平台加密存储，进程退出后访问令牌和刷新凭据仍属于同次登录。 */
internal class AccountSession(val access: String, val refresh: String?, val expiry: Long?, val loginTime: Long,
    val accountId: String? = null, val username: String? = null) {
    fun identity(profile: ServerProfile, status: IdentityStatus = IdentityStatus.Valid): LoginIdentity? {
        if (accountId == null || username == null) return null
        return LoginIdentity(profile.id, profile.source, profile.name, username, accountId, loginTime, expiry, status,
            renewable = profile.source == IdentitySource.Official && refresh != null)
    }

    fun encode(profile: ServerProfile) = buildJsonObject {
        put("origin", profile.url); put("fingerprint", profile.fingerprint); put("access_token", access)
        refresh?.let { put("refresh_token", it) }; expiry?.let { put("expires_at", it) }
        put("login_time", loginTime); put("account_id", accountId); put("username", username)
    }.toString()

    companion object {
        fun issued(response: JsonObject, now: Long, loginTime: Long, previous: AccountSession? = null): AccountSession {
            val account = response["account"] as? JsonObject ?: throw InputFailure("invalid_response")
            val id = account.requiredText("account_id")
            if (previous?.accountId != null && previous.accountId != id) throw InputFailure("identity_changed")
            val expiry = response.integer("expires_at") ?: throw InputFailure("invalid_response")
            if (response.requiredText("token_type") != "Bearer" || expiry <= now) throw InputFailure("invalid_response")
            return AccountSession(response.requiredText("access_token"), response.text("refresh_token") ?: previous?.refresh,
                expiry, loginTime, id, account.requiredText("username"))
        }
    }
}

internal fun readSession(secrets: SecretStore, profile: ServerProfile): AccountSession? {
    val raw = secrets.read(profile.tokenKey) ?: return null
    if (!raw.startsWith("{")) return AccountSession(raw, null,
        secrets.read("expiry-${profile.id}")?.toLongOrNull(), secrets.read("login-time-${profile.id}")?.toLongOrNull() ?: 0)
    if (profile.source != IdentitySource.Official) return null
    val saved = parseObject(raw)
    if (saved.text("origin") != profile.url || saved.text("fingerprint") != profile.fingerprint) return null
    return AccountSession(saved.requiredText("access_token"), saved.text("refresh_token"), saved.integer("expires_at"),
        saved.integer("login_time") ?: 0, saved.requiredText("account_id"), saved.requiredText("username"))
}

internal fun Throwable.credentialRejected() = noticeFor(this).code in setOf("unauthorized", "unauthenticated", "invalid_credentials")

internal suspend fun BackendClient.verifySession(profile: ServerProfile, saved: AccountSession, now: Long): AccountSession {
    val refresh = saved.refresh
    if (refresh == null || saved.expiry == null || saved.expiry > now + 120) {
        try {
            if (profile.source != IdentitySource.Official && saved.expiry != null && saved.expiry <= now) throw InputFailure("unauthorized")
            val account = request(profile, "GET", "/v0/account", token = saved.access)
            val id = account.requiredText("account_id")
            if (saved.accountId != null && saved.accountId != id) throw InputFailure("identity_changed")
            return AccountSession(saved.access, refresh, saved.expiry, saved.loginTime, id, account.requiredText("username"))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { if (refresh == null || !error.credentialRejected()) throw error }
    }
    val response = request(profile, "POST", "/v0/auth/refresh", body = buildJsonObject { put("refresh_token", refresh) })
    return AccountSession.issued(response, now, saved.loginTime, saved)
}

internal val ServerProfile.deviceCacheKey get() = "profile-$id-devices"

internal fun saveDeviceCache(secrets: SecretStore, profile: ServerProfile, identity: LoginIdentity, snapshot: ServerSnapshot) {
    val items = snapshot.devices.map { device -> buildJsonObject {
        put("device_id", device.id); put("display_name", device.name); put("platform", device.platform)
    } }
    val cache = buildJsonObject {
        put("origin", profile.url); put("account_id", identity.accountId); put("items", JsonArray(items))
    }.toString()
    if (secrets.read(profile.deviceCacheKey) != cache) secrets.write(profile.deviceCacheKey, cache)
}

internal fun readDeviceCache(secrets: SecretStore, profile: ServerProfile, identity: LoginIdentity): ServerSnapshot? {
    val cache = secrets.read(profile.deviceCacheKey)?.let(::parseObject) ?: return null
    if (cache.text("origin") != profile.url || cache.text("account_id") != identity.accountId) return null
    val devices = (cache["items"] as? JsonArray)?.map { item ->
        val device = item as JsonObject
        RemoteDevice(profile.id, device.requiredText("device_id"), device.requiredText("display_name"), device.requiredText("platform"), false, false, 0)
    } ?: return null
    return ServerSnapshot(devices = devices)
}
