// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.SecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 整个可续期会话一次写入平台加密存储，进程退出后访问令牌和刷新凭据仍属于同次登录。 */
internal class AccountSession(
    val access: String,
    val refresh: String?,
    val expiry: Long?,
    val loginTime: Long,
    val accountId: String? = null,
    val username: String? = null,
    val refreshAfter: Long? = null,
) {
    fun identity(profile: ServerProfile, status: IdentityStatus = IdentityStatus.Valid): LoginIdentity? {
        if (accountId == null || username == null) return null
        return LoginIdentity(profile.id, profile.source, profile.name, username, accountId, loginTime, expiry, status,
            renewable = refresh != null)
    }

    fun encode(profile: ServerProfile) = buildJsonObject {
        put("origin", runCatching { normalizeOrigin(profile.url) }.getOrDefault(profile.url))
        put("fingerprint", profile.fingerprint); put("access_token", access)
        refresh?.let { put("refresh_token", it) }; expiry?.let { put("expires_at", it) }
        refreshAfter?.let { put("refresh_after", it) }
        put("login_time", loginTime); put("account_id", accountId); put("username", username)
    }.toString()

    companion object {
        fun issued(response: JsonObject, now: Long, loginTime: Long, previous: AccountSession? = null): AccountSession {
            val account = response["account"] as? JsonObject ?: throw InputFailure("invalid_response")
            val id = account.requiredText("account_id")
            if (previous?.accountId != null && previous.accountId != id) throw InputFailure("identity_changed")
            val expiry = response.integer("expires_at") ?: throw InputFailure("invalid_response")
            if (response.requiredText("token_type") != "Bearer" || expiry <= now) throw InputFailure("invalid_response")
            val ttl = (expiry - now).coerceAtLeast(0L)
            // 12 小时短效访问令牌提前 3 小时自动用 30 天长效 RT 换新；短生命周期测试令牌按 1/4（至少 120 秒）提前续期。
            val lead = (ttl / 4L).coerceIn(120L, 14_400L)
            return AccountSession(response.requiredText("access_token"), response.text("refresh_token") ?: previous?.refresh,
                expiry, loginTime, id, account.requiredText("username"), expiry - lead)
        }
    }
}

internal fun readSession(secrets: SecretStore, profile: ServerProfile): AccountSession? {
    val raw = secrets.read(profile.tokenKey) ?: return null
    if (!raw.startsWith("{")) return AccountSession(raw, null,
        secrets.read("expiry-${profile.id}")?.toLongOrNull(), secrets.read("login-time-${profile.id}")?.toLongOrNull() ?: 0)
    val saved = parseObject(raw)
    val savedOrigin = saved.text("origin")?.let { runCatching { normalizeOrigin(it) }.getOrDefault(it) }
    val profileOrigin = runCatching { normalizeOrigin(profile.url) }.getOrDefault(profile.url)
    if (savedOrigin != profileOrigin || saved.text("fingerprint") != profile.fingerprint) return null
    return AccountSession(saved.requiredText("access_token"), saved.text("refresh_token"), saved.integer("expires_at"),
        saved.integer("login_time") ?: 0, saved.requiredText("account_id"), saved.requiredText("username"),
        saved.integer("refresh_after"))
}

internal fun Throwable.credentialRejected() = noticeFor(this).code in setOf("unauthorized", "unauthenticated", "invalid_credentials")

internal suspend fun BackendClient.verifySession(profile: ServerProfile, saved: AccountSession, now: Long): AccountSession {
    val refresh = saved.refresh
    val proactiveDeadline = saved.refreshAfter ?: saved.expiry?.let { exp ->
        val lead = if (saved.loginTime > 0 && exp - saved.loginTime / 1000 >= 7_200L) 1_800L else 120L
        exp - lead
    }
    if (refresh == null || proactiveDeadline == null || proactiveDeadline > now) {
        try {
            if (profile.source != IdentitySource.Official && saved.expiry != null && saved.expiry <= now) throw InputFailure("unauthorized")
            val account = request(profile, "GET", "/v0/account", token = saved.access)
            val id = account.requiredText("account_id")
            if (saved.accountId != null && saved.accountId != id) throw InputFailure("identity_changed")
            return AccountSession(saved.access, refresh, saved.expiry, saved.loginTime, id, account.requiredText("username"), saved.refreshAfter)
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
        device.assistId?.let { put("assist_id", it) }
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
        RemoteDevice(profile.id, device.requiredText("device_id"), device.requiredText("display_name"), device.requiredText("platform"), false, false, 0, device.text("assist_id"))
    } ?: return null
    return ServerSnapshot(devices = devices)
}
