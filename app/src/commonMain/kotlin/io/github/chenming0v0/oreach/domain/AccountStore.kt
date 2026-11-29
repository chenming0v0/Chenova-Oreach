// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.SecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.TimeSource
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class AccountStore(
    engine: EnginePort,
    secrets: SecretStore,
    private val scope: CoroutineScope,
    private val storageDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    // 官方地址由可信发行配置注入，不凭服务器自报的 deployment_mode 升格。
    private val officialServer: ServerProfile? = null,
) {
    private val repository = ProfileRepository(secrets)
    private val backend = BackendClient(engine)
    private val mutable = MutableStateFlow(AccountState())
    private var restorationPending = true
    val state = mutable.asStateFlow()

    fun load() = act {
        restorationPending = true
        val saved = stored { repository.load() }.map { it.copy(source = IdentitySource.SelfHosted) }
        val official = officialServer?.copy(source = IdentitySource.Official)
        val profiles = if (official == null) saved else saved.filterNot { it.id == official.id || it.url == official.url } + official
        val selected = stored { repository.selected() }.let { id -> profiles.firstOrNull { it.id == id } } ?: profiles.firstOrNull()
        val tokens = profiles.filter { stored { repository.token(it) } != null }.map { it.id }.toSet()
        mutable.value = AccountState(
            profiles = profiles, selectedId = selected?.id, busy = true, loaded = true,
            storedProfileIds = tokens, pinnedIdentityId = stored { repository.pinnedIdentity() }, now = nowMillis() / 1000,
        )
    }

    fun select(profile: ServerProfile) = act {
        if (mutable.value.profiles.none { it.id == profile.id }) throw InputFailure("invalid_input")
        stored { repository.select(profile.id) }
        mutable.value = mutable.value.copy(selectedId = profile.id)
    }

    fun pinIdentity(id: String?) = act {
        if (id != null && mutable.value.identities.none { it.id == id && it.validAt(nowMillis() / 1000) }) throw InputFailure("unauthorized")
        stored { repository.pinIdentity(id) }
        mutable.value = mutable.value.copy(pinnedIdentityId = id, identityMessage = if (id == null) "已恢复自动选择身份。" else "已置顶此身份。")
    }

    fun saveProfile(name: String, url: String, fingerprint: String, certificate: String, trustConfirmed: Boolean) = act {
        val origin = normalizeOrigin(url)
        val pin = normalizeFingerprint(fingerprint)
        if (name.isBlank() || name.length > 80) throw InputFailure("invalid_input")
        val previous = mutable.value.profiles.firstOrNull { it.url == origin }
        if (previous?.source == IdentitySource.Official) throw InputFailure("invalid_input")
        if ((pin.isNotEmpty() || previous?.pinned == true) && !trustConfirmed) throw InputFailure("fingerprint")
        if (certificate.isNotBlank() && (pin.isEmpty() || !certificate.trim().startsWith("-----BEGIN CERTIFICATE-----"))) throw InputFailure("invalid_input")
        val profile = ServerProfile(previous?.id ?: stored { repository.newId() }, name.trim(), origin, pin, certificate.trim())
        val changedTrust = previous != null && (previous.fingerprint != pin || previous.certificatePem != profile.certificatePem)
        if (changedTrust) {
            stored { repository.clearToken(previous!!) }
            invalidate(profile.id, IdentityStatus.Expired, clearStored = true)
        }
        val profiles = mutable.value.profiles.filterNot { it.id == profile.id } + profile
        stored { repository.save(profiles); repository.select(profile.id) }
        mutable.value = mutable.value.copy(
            profiles = profiles, selectedId = profile.id,
            identities = mutable.value.identities.map { if (it.id == profile.id) it.copy(sourceName = profile.name) else it },
            message = if (changedTrust) "证书信任配置已更新，请重新登录。" else "服务器配置已保存。",
        )
    }

    fun removeSelected() = act {
        val profile = mutable.value.selected ?: return@act
        if (profile.source == IdentitySource.Official) throw InputFailure("invalid_input")
        stored { repository.clearToken(profile) }
        invalidate(profile.id, IdentityStatus.SignedOut, clearStored = true)
        val remaining = mutable.value.profiles.filterNot { it.id == profile.id }
        stored { repository.save(remaining); repository.select(remaining.firstOrNull()?.id.orEmpty()) }
        mutable.value = mutable.value.copy(
            profiles = remaining, selectedId = remaining.firstOrNull()?.id,
            identities = mutable.value.identities.filterNot { it.id == profile.id }, message = "已移除本地配置和令牌。",
        )
    }

    fun login(username: String, password: String) = act {
        val profile = mutable.value.selected ?: throw InputFailure("invalid_input")
        if (username.isBlank() || password.isEmpty()) throw InputFailure("invalid_input")
        val response = backend.request(profile, "POST", "/v0/auth/login", body = buildJsonObject {
            put("username", username.trim()); put("password", password)
        })
        val token = response.requiredText("access_token")
        if (response.requiredText("token_type") != "Bearer") throw InputFailure("invalid_response")
        val expiresAt = response.integer("expires_at") ?: throw InputFailure("invalid_response")
        if (expiresAt <= nowMillis() / 1000) throw InputFailure("unauthorized")
        val account = response["account"] as? JsonObject ?: throw InputFailure("invalid_response")
        val identity = LoginIdentity(profile.id, profile.source, profile.name, account.requiredText("username"),
            account.requiredText("account_id"), nowMillis(), expiresAt)
        stored { repository.saveToken(profile, token); repository.saveExpiry(profile, expiresAt); repository.saveLoginTime(profile, identity.lastLoginAt) }
        accept(identity)
        refreshServer(profile)
        mutable.value = mutable.value.copy(message = "账号已通过服务器验证。")
    }

    fun verifyAccount() = act {
        val profile = mutable.value.selected ?: throw InputFailure("invalid_input")
        verify(profile)
        refreshServer(profile)
        mutable.value = mutable.value.copy(message = if (mutable.value.servers[profile.id]?.notice == null) "账号会话与设备列表已更新。" else "账号已验证，设备列表暂时无法刷新。")
    }

    /** 启动及定期刷新时逐服务器验证，某个服务器失败不覆盖其他身份。 */
    fun refreshAccounts() = act {
        for (profile in mutable.value.profiles) {
            if (profile.id !in mutable.value.storedProfileIds) continue
            try { verify(profile); refreshServer(profile)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                mutable.value = mutable.value.copy(servers = mutable.value.servers + (profile.id to ServerSnapshot(notice = noticeFor(error))))
            }
        }
        restorationPending = false
        reconcile()
    }

    fun loadMoreDevices(profileId: String) = act {
        val profile = mutable.value.profiles.firstOrNull { it.id == profileId } ?: return@act
        val snapshot = mutable.value.servers[profileId] ?: return@act
        val cursor = snapshot.nextCursor ?: return@act
        val token = stored { repository.token(profile) } ?: throw InputFailure("unauthorized")
        val response = backend.request(profile, "GET", "/v0/devices?cursor=${queryValue(cursor)}", token = token)
        mutable.value = mutable.value.copy(servers = mutable.value.servers + (profileId to snapshot.copy(
            devices = (snapshot.devices + readDevices(profileId, response)).distinctBy { it.id }, nextCursor = response.text("next_cursor"),
        )))
    }

    fun expireIdentities() = act(clearFeedback = false) { reconcile() }

    fun logout() = act(start = CoroutineStart.UNDISPATCHED) {
        val profile = mutable.value.selected ?: return@act
        var remoteFailure: Notice? = null
        try {
            val token = stored { repository.token(profile) }
            if (token != null) backend.request(profile, "POST", "/v0/auth/logout", token = token)
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: Exception) { remoteFailure = noticeFor(error)
        } finally {
            // 点击即进入清理路径；页面取消和迟到的网络成功均不能保留本地令牌。
            withContext(NonCancellable) {
                stored { repository.clearToken(profile) }
                invalidate(profile.id, IdentityStatus.SignedOut, clearStored = true)
                mutable.value = mutable.value.copy(message = "本地令牌已清除；服务器撤销结果未确认。")
            }
        }
        mutable.value = mutable.value.copy(notice = remoteFailure,
            message = if (remoteFailure == null) "已退出账号。" else "本地令牌已清除；服务器撤销失败，令牌将按服务端有效期过期。")
    }

    private suspend fun verify(profile: ServerProfile) {
        try {
            val token = stored { repository.token(profile) } ?: throw InputFailure("unauthorized")
            val expiry = stored { repository.expiry(profile) }
            if (expiry != null && expiry <= nowMillis() / 1000) throw InputFailure("unauthorized")
            val response = backend.request(profile, "GET", "/v0/account", token = token)
            accept(LoginIdentity(profile.id, profile.source, profile.name, response.requiredText("username"),
                response.requiredText("account_id"), stored { repository.loginTime(profile) }, expiry))
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: Exception) {
            invalidate(profile.id, IdentityStatus.Expired)
            throw error
        }
    }

    private suspend fun refreshServer(profile: ServerProfile) {
        val started = TimeSource.Monotonic.markNow()
        var latency: LatencySample? = null
        try {
            val capabilities = backend.request(profile, "GET", "/v0/capabilities")
            latency = LatencySample(LatencyTarget.Server, profile.id, nowMillis(), started.elapsedNow().inWholeMicroseconds / 1000.0)
            val features = capabilities["features"] as? JsonObject ?: throw InputFailure("invalid_response")
            val token = stored { repository.token(profile) } ?: throw InputFailure("unauthorized")
            val response = if (features.flag("devices")) backend.request(profile, "GET", "/v0/devices", token = token) else null
            mutable.value = mutable.value.copy(servers = mutable.value.servers + (profile.id to ServerSnapshot(
                devices = response?.let { readDevices(profile.id, it) }.orEmpty(), devicesSupported = features.flag("devices"),
                relaySupported = profile.source != IdentitySource.Official && features.flag("relay"), loadedAt = nowMillis(),
                nextCursor = response?.text("next_cursor"), latency = latency,
            )))
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: Exception) {
            val notice = noticeFor(error)
            if (notice.code in listOf("unauthorized", "invalid_credentials")) invalidate(profile.id, IdentityStatus.Expired)
            mutable.value = mutable.value.copy(servers = mutable.value.servers + (profile.id to ServerSnapshot(
                latency = latency ?: LatencySample(LatencyTarget.Server, profile.id, nowMillis(), reachable = false), notice = notice,
            )))
        }
    }

    private fun accept(identity: LoginIdentity) {
        mutable.value = mutable.value.copy(identities = mutable.value.identities.filterNot { it.id == identity.id } + identity,
            storedProfileIds = mutable.value.storedProfileIds + identity.id, now = nowMillis() / 1000)
    }

    private suspend fun invalidate(id: String, status: IdentityStatus, clearStored: Boolean = false) {
        mutable.value = mutable.value.copy(
            identities = mutable.value.identities.map { if (it.id == id) it.copy(status = status) else it },
            storedProfileIds = if (clearStored) mutable.value.storedProfileIds - id else mutable.value.storedProfileIds,
            servers = mutable.value.servers - id,
        )
        if (mutable.value.pinnedIdentityId == id) {
            stored { repository.pinIdentity(null) }
            mutable.value = mutable.value.copy(pinnedIdentityId = null, identityMessage = "置顶身份已失效或退出，已恢复自动选择。")
        }
    }

    private suspend fun reconcile() {
        val before = IdentitySelection(mutable.value.identities, mutable.value.pinnedIdentityId)
        if (restorationPending && before.identities.isEmpty() && mutable.value.storedProfileIds.isNotEmpty()) return
        val after = before.reconciled(nowMillis() / 1000)
        if (before.pinnedId != after.pinnedId) stored { repository.pinIdentity(after.pinnedId) }
        mutable.value = mutable.value.copy(identities = after.identities, pinnedIdentityId = after.pinnedId, now = nowMillis() / 1000,
            identityMessage = if (before.pinnedId != after.pinnedId) "置顶身份已失效，已恢复自动选择。" else mutable.value.identityMessage)
    }

    private fun act(start: CoroutineStart = CoroutineStart.DEFAULT, clearFeedback: Boolean = true, block: suspend () -> Unit) {
        if (mutable.value.busy) return
        mutable.value = mutable.value.copy(busy = true,
            notice = if (clearFeedback) null else mutable.value.notice,
            message = if (clearFeedback) null else mutable.value.message, now = nowMillis() / 1000)
        scope.launch(start = start) {
            try { block()
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                val notice = noticeFor(error).let { if (it.code == "identity_changed") noticeForCode("fingerprint") else it }
                mutable.value = mutable.value.copy(notice = notice)
            } finally { mutable.value = mutable.value.copy(busy = false) }
        }
    }

    private suspend fun <T> stored(block: () -> T): T = withContext(storageDispatcher) { block() }
}
