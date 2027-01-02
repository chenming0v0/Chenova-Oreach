// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.SecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class AccountStore(
    engine: EnginePort,
    private val secrets: SecretStore,
    private val scope: CoroutineScope,
    private val storageDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    // 官方地址由可信发行配置注入，不凭服务器自报的 deployment_mode 升格。
    private val officialServer: ServerProfile? = null,
    private val localDevice: LocalDevice? = null,
    sameAccountHost: Boolean = false,
) {
    private val repository = ProfileRepository(secrets)
    private val deviceRepository = LocalDeviceRepository(secrets)
    private val control = AccountControl(engine, sameAccountHost)
    private val backend = BackendClient(engine)
    private val officialQr = OfficialQrRemote(backend, officialServer)
    private val mutable = MutableStateFlow(AccountState())
    private var restorationPending = true
    private var deviceRefresh: Job? = null
    private data class DeviceReadKey(val profile: String, val account: String, val instance: String, val device: String, val expiry: Long)
    private val nextDeviceRead = mutableMapOf<DeviceReadKey, Long>()
    private var tailscaleVerified = false
    val state = mutable.asStateFlow()

    fun load() = act {
        restorationPending = true
        val saved = stored { repository.load() }.map { it.copy(source = IdentitySource.SelfHosted) }
        val official = officialServer?.copy(source = IdentitySource.Official)
        val profiles = if (official == null) saved else saved.filterNot { it.id == official.id || it.url == official.url } + official
        val selected = stored { repository.selected() }.let { id -> profiles.firstOrNull { it.id == id } } ?: profiles.firstOrNull()
        val sessions = stored {
            profiles.associateWith { profile ->
                runCatching { repository.session(profile) }.getOrNull()
            }
        }
        val cachedIdentities = sessions.mapNotNull { (profile, session) ->
            session?.identity(profile, IdentityStatus.Unverified)
        }
        val cachedIdentity = cachedIdentities.firstOrNull { it.source == IdentitySource.Official }
        val cachedDevices = if (official != null && cachedIdentity != null) stored {
            // 缓存只供离线展示，损坏时仍要继续恢复账号和重新拉取列表。
            runCatching { readDeviceCache(secrets, official, cachedIdentity) }.getOrNull()
        } else null
        val tokens = sessions.filterValues { it != null }.keys.map { it.id }.toSet()
        mutable.value = AccountState(
            pausedProfileIds = profiles.filter { stored { repository.registrationPaused(it) } }.map { it.id }.toSet(),
            localDevice = localDevice?.checked() ?: stored { deviceRepository.load() },
            profiles = profiles, selectedId = selected?.id, busy = true, loaded = true,
            identities = cachedIdentities, servers = if (official != null && cachedDevices != null) mapOf(official.id to cachedDevices) else emptyMap(),
            storedProfileIds = tokens, pinnedIdentityId = stored { repository.pinnedIdentity() }, now = nowMillis() / 1000,
        )
    }

    fun select(profile: ServerProfile) = act {
        if (mutable.value.profiles.none { it.id == profile.id }) throw InputFailure("invalid_input")
        stored { repository.select(profile.id) }
        mutable.value = mutable.value.copy(selectedId = profile.id)
    }

    fun pinIdentity(id: String?) = act {
        if (id != null && mutable.value.identities.none { it.id == id && it.rememberedAt(nowMillis() / 1000) }) throw InputFailure("unauthorized")
        stored { repository.pinIdentity(id) }
        mutable.value = mutable.value.copy(pinnedIdentityId = id, identityMessage = if (id == null) "已恢复自动选择身份。" else "已置顶此身份。")
    }

    fun saveProfile(
        name: String,
        url: String,
        fingerprint: String,
        certificate: String,
        trustConfirmed: Boolean,
        existingProfileId: String? = null,
    ) = act {
        val origin = normalizeOrigin(url)
        val pin = normalizeFingerprint(fingerprint)
        if (name.isBlank() || name.length > 80) throw InputFailure("invalid_input")
        val previous = if (existingProfileId == null) mutable.value.profiles.firstOrNull { it.url == origin }
            else mutable.value.profiles.firstOrNull { it.id == existingProfileId }
        if (existingProfileId != null && previous == null) throw InputFailure("invalid_input")
        if (mutable.value.profiles.any { it.url == origin && it.id != previous?.id }) throw InputFailure("invalid_input")
        if (previous?.source == IdentitySource.Official) throw InputFailure("invalid_input")
        if ((pin.isNotEmpty() || previous?.pinned == true) && !trustConfirmed) throw InputFailure("fingerprint")
        if (certificate.isNotBlank() && (pin.isEmpty() || !certificate.trim().startsWith("-----BEGIN CERTIFICATE-----"))) throw InputFailure("invalid_input")
        val profile = ServerProfile(previous?.id ?: stored { repository.newId() }, name.trim(), origin, pin, certificate.trim())
        val changedEndpointOrTrust = previous != null &&
            (previous.url != origin || previous.fingerprint != pin || previous.certificatePem != profile.certificatePem)
        if (changedEndpointOrTrust) {
            val oldProfile = previous!!
            val hasAuthorization = oldProfile.id in mutable.value.storedProfileIds ||
                oldProfile.id in mutable.value.controls || stored { repository.token(oldProfile) != null }
            if (hasAuthorization) retire(oldProfile)
            stored { repository.clearToken(oldProfile) }
            invalidate(profile.id, IdentityStatus.Expired, clearStored = true)
        }
        val profiles = mutable.value.profiles.filterNot { it.id == profile.id } + profile
        stored { repository.save(profiles); repository.select(profile.id) }
        mutable.value = mutable.value.copy(
            profiles = profiles, selectedId = profile.id,
            identities = mutable.value.identities.map { if (it.id == profile.id) it.copy(sourceName = profile.name) else it },
            registrationModes = if (changedEndpointOrTrust) mutable.value.registrationModes - profile.id else mutable.value.registrationModes,
            passwordDisplayRevision = mutable.value.passwordDisplayRevision + (if (changedEndpointOrTrust) 1L else 0L),
            message = if (changedEndpointOrTrust) "服务器地址或证书信任配置已更新，请重新登录。" else "服务器配置已保存。",
        )
    }

    fun removeSelected() = act(start = CoroutineStart.UNDISPATCHED) {
        val profile = mutable.value.selected ?: return@act
        if (profile.source == IdentitySource.Official) throw InputFailure("invalid_input")

        var pending = false
        var remoteFailure: Notice? = null
        var cancelled: CancellationException? = null
        try {
            pending = retire(profile) == "pending"
        } catch (error: CancellationException) {
            cancelled = error
        } catch (error: Exception) {
            remoteFailure = noticeFor(error)
        }

        val remaining = mutable.value.profiles.filterNot { it.id == profile.id }
        var cleanupFailure: Notice? = null
        withContext(NonCancellable) {
            suspend fun attemptLocalCleanup(action: suspend () -> Unit) {
                try { action() }
                catch (error: Exception) { if (cleanupFailure == null) cleanupFailure = noticeFor(error) }
            }

            // 页面取消或注销失败都不能打断目标 profile 的本地密钥与配置清理。
            for (key in listOf(
                profile.tokenKey,
                profile.passwordKey,
                "expiry-${profile.id}",
                "login-time-${profile.id}",
                "registration-paused-${profile.id}",
            )) {
                attemptLocalCleanup { stored { secrets.delete(key) } }
            }
            if (mutable.value.pinnedIdentityId == profile.id) {
                attemptLocalCleanup { stored { repository.pinIdentity(null) } }
            }
            attemptLocalCleanup { stored { repository.save(remaining) } }
            attemptLocalCleanup { stored { repository.select(remaining.firstOrNull()?.id.orEmpty()) } }

            val current = mutable.value
            val message = when {
                cleanupFailure != null && pending ->
                    "当前列表已移除目标服务器；本地清理未完整完成；远端撤销仍在处理中，请查看诊断代码。"
                cleanupFailure != null && (remoteFailure != null || cancelled != null) ->
                    "当前列表已移除目标服务器；本地清理未完整完成；远端撤销未确认，请查看诊断代码。"
                cleanupFailure != null ->
                    "当前列表已移除目标服务器；本地清理未完整完成，请查看诊断代码。"
                remoteFailure != null || cancelled != null ->
                    "当前列表已移除目标服务器；本地配置、令牌和密码清理已完成；远端撤销未确认，请查看诊断代码。"
                pending -> "本地服务器配置、令牌和密码已清理；远端撤销处理中。"
                else -> "已移除本地配置、令牌和密码。"
            }
            mutable.value = current.copy(
                profiles = remaining,
                selectedId = remaining.firstOrNull()?.id,
                identities = current.identities.filterNot { it.id == profile.id },
                pinnedIdentityId = current.pinnedIdentityId.takeUnless { it == profile.id },
                identityMessage = if (current.pinnedIdentityId == profile.id)
                    "置顶身份已失效或退出，已恢复自动选择。" else current.identityMessage,
                storedProfileIds = current.storedProfileIds - profile.id,
                pausedProfileIds = current.pausedProfileIds - profile.id,
                controls = current.controls - profile.id,
                servers = current.servers - profile.id,
                registrationModes = current.registrationModes - profile.id,
                passwordDisplayRevision = current.passwordDisplayRevision + 1,
                notice = cleanupFailure?.copy(remoteCode = remoteFailure?.code) ?: remoteFailure,
                message = message,
            )
        }
        cancelled?.let { throw it }
    }

    fun login(username: String, password: String) = act {
        val profile = mutable.value.selected ?: throw InputFailure("invalid_input")
        if (username.isBlank() || password.isEmpty()) throw InputFailure("invalid_input")
        val response = backend.request(profile, "POST", "/v0/auth/login", persistentSession = true, body = buildJsonObject {
            put("username", username.trim()); put("password", password)
        })
        acceptLogin(profile, response, password)
    }

    internal suspend fun beginOfficialQrLogin(): OfficialQrChallenge = officialQr.begin(
        (mutable.value.localDevice?.name ?: localDevice?.name ?: "Windows 电脑").take(64),
    )

    internal suspend fun previewOfficialQrLogin(requestId: String): OfficialQrPreview =
        withOfficialAccountToken { token -> officialQr.preview(requestId, token) }

    internal suspend fun approveOfficialQrLogin(preview: OfficialQrPreview) =
        withOfficialAccountToken { token -> officialQr.approve(preview, token) }

    internal suspend fun pollOfficialQrLogin(challenge: OfficialQrChallenge): Boolean {
        val response = officialQr.poll(challenge) ?: return false
        val profile = officialQr.profile()
        withContext(NonCancellable) { acceptLogin(profile, response, password = null) }
        return true
    }

    internal suspend fun cancelOfficialQrLogin(challenge: OfficialQrChallenge) = officialQr.cancel(challenge)

    private suspend fun <T> withOfficialAccountToken(action: suspend (String) -> T): T {
        val profile = officialQr.profile()
        if (mutable.value.identities.none { it.id == profile.id && it.validAt(nowMillis() / 1000) }) verify(profile)
        val token = stored { repository.token(profile) } ?: throw InputFailure("unauthorized")
        return try {
            action(token)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (!error.credentialRejected()) throw error
            verify(profile)
            val refreshed = stored { repository.token(profile) } ?: throw InputFailure("unauthorized")
            action(refreshed)
        }
    }

    private suspend fun acceptLogin(profile: ServerProfile, response: JsonObject, password: String?) {
        val loginTime = nowMillis()
        val session = AccountSession.issued(response, loginTime / 1000, loginTime)
        val identity = requireNotNull(session.identity(profile))
        stored {
            if (profile.source == IdentitySource.Official || session.refresh != null) {
                secrets.write(profile.tokenKey, session.encode(profile))
            } else {
                repository.saveToken(profile, session.access)
                repository.saveExpiry(profile, requireNotNull(session.expiry))
                repository.saveLoginTime(profile, loginTime)
            }
            if (password == null) repository.clearPassword(profile) else repository.savePassword(profile, password)
        }
        accept(identity)
        mutable.value = mutable.value.copy(passwordDisplayRevision = mutable.value.passwordDisplayRevision + 1)
        resumeRegistration(profile)
        refreshServer(profile)
        mutable.value = mutable.value.copy(message = if (profile.id in mutable.value.controls) "账号已验证，当前设备已注册。" else "账号已验证；当前设备尚未注册，请查看服务器提示。")
    }

    fun refreshRegistrationMode(profileId: String) = act {
        val profile = mutable.value.profiles.firstOrNull { it.id == profileId } ?: throw InputFailure("invalid_input")
        val mode = registrationMode(profile)
        mutable.value = mutable.value.copy(registrationModes = mutable.value.registrationModes + (profileId to mode),
            message = "服务器注册策略已读取。")
    }

    /** 注册只创建账号；不会保存密码、登录令牌或触发设备注册。 */
    fun registerAccount(profileId: String, username: String, password: String, inviteCode: String) = act {
        val profile = mutable.value.profiles.firstOrNull { it.id == profileId } ?: throw InputFailure("invalid_input")
        val name = username.trim()
        registrationInputError(name, password)?.let { throw InputFailure(it) }
        val mode = registrationMode(profile)
        mutable.value = mutable.value.copy(registrationModes = mutable.value.registrationModes + (profileId to mode))
        when (mode) {
            RegistrationMode.Closed -> throw InputFailure("registration_closed")
            RegistrationMode.Unavailable -> throw InputFailure("registration_unavailable")
            RegistrationMode.Invite -> if (inviteCode.isBlank()) throw InputFailure("invite_invalid")
            RegistrationMode.Open -> Unit
        }
        val response = backend.request(profile, "POST", "/v0/auth/register", body = buildJsonObject {
            put("username", name); put("password", password)
            if (mode == RegistrationMode.Invite) put("invite_code", inviteCode)
        })
        if (response.requiredText("username") != name || response.requiredText("account_id").isBlank() || response.integer("created_at") == null)
            throw InputFailure("invalid_response")
        mutable.value = mutable.value.copy(message = "账号已创建，请使用登录表单登录。")
    }

    private suspend fun registrationMode(profile: ServerProfile): RegistrationMode {
        val response = backend.request(profile, "GET", "/v0/capabilities")
        val features = response["features"] as? JsonObject ?: throw InputFailure("invalid_response")
        if (!features.flag("accounts")) return RegistrationMode.Unavailable
        return when (response.requiredText("registration_mode")) {
            "open" -> RegistrationMode.Open
            "invite" -> RegistrationMode.Invite
            "closed" -> RegistrationMode.Closed
            else -> throw InputFailure("invalid_response")
        }
    }

    fun verifyAccount() = act {
        val profile = mutable.value.selected ?: throw InputFailure("invalid_input")
        verify(profile)
        resumeRegistration(profile)
        refreshServer(profile)
        mutable.value = mutable.value.copy(message = if (mutable.value.servers[profile.id]?.notice == null) "账号会话与设备列表已更新。" else "账号已验证，设备列表暂时无法刷新。")
    }

    /** 启动及定期刷新时逐服务器验证，某个服务器失败不覆盖其他身份。 */
    fun refreshAccounts() = act {
        for (profile in mutable.value.profiles) {
            if (profile.id !in mutable.value.storedProfileIds) continue
            try { verify(profile); refreshServer(profile)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (_: Exception) { /* verify 已按服务器记录失败，继续刷新其他账号。 */ }
        }
        restorationPending = false
        reconcile()
    }

    /** HTTPS往返耗时与设备RTT分开记录；失败保留原设备列表。 */
    fun measureServer(profileId: String) = act {
        val profile = mutable.value.profiles.firstOrNull { it.id == profileId } ?: throw InputFailure("invalid_input")
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        val sample = try {
            backend.request(profile, "GET", "/v0/capabilities")
            LatencySample(LatencyTarget.Server, profile.url, nowMillis(), started.elapsedNow().inWholeMicroseconds / 1000.0)
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: Exception) {
            val previous = mutable.value.servers[profileId] ?: ServerSnapshot()
            mutable.value = mutable.value.copy(servers = mutable.value.servers + (profileId to previous.copy(
                latency = LatencySample(LatencyTarget.Server, profile.url, nowMillis(), reachable = false))))
            throw error
        }
        val previous = mutable.value.servers[profileId] ?: ServerSnapshot()
        mutable.value = mutable.value.copy(servers = mutable.value.servers + (profileId to previous.copy(latency = sample)),
            message = "到服务器的 HTTPS 耗时已更新。")
    }

    fun loadMoreDevices(profileId: String) = act {
        val profile = mutable.value.profiles.firstOrNull { it.id == profileId } ?: return@act
        val snapshot = mutable.value.servers[profileId] ?: return@act
        val cursor = snapshot.nextCursor ?: return@act
        val next = control.devices(profileId, cursor)
        updateDevices(profile, snapshot.copy(devices = (snapshot.devices + next.devices).distinctBy { it.id }, nextCursor = next.nextCursor))
    }

    fun renameDevice(profileId: String, deviceId: String, displayName: String, userConfirmed: Boolean) = act {
        if (!userConfirmed) throw InputFailure("permission_denied")
        val name = displayName.trim()
        if (name.isEmpty() || name.count { it !in '\uDC00'..'\uDFFF' } > 64 || name.encodeToByteArray().size > 128)
            throw InputFailure("invalid_input")
        val profile = mutable.value.profiles.firstOrNull { it.id == profileId } ?: throw InputFailure("invalid_input")
        if (profile.source == IdentitySource.Tailscale) throw InputFailure("unsupported")
        if (profile.source == IdentitySource.Official && mutable.value.identities.none { it.id == profileId && it.validAt(nowMillis() / 1000) }) verify(profile)
        val now = nowMillis() / 1000
        if (mutable.value.identities.none { it.id == profileId && it.source == profile.source && it.validAt(now) }) throw InputFailure("unauthorized")
        val token = stored { repository.token(profile) } ?: throw InputFailure("unauthorized")
        val server = mutable.value.servers[profileId] ?: throw InputFailure("invalid_state")
        if (server.devices.none { it.profileId == profileId && it.id == deviceId }) throw InputFailure("not_found")
        val response = try {
            backend.request(profile, "PATCH", "/v0/devices/${queryValue(deviceId)}",
                body = buildJsonObject { put("display_name", name) }, token = token)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val canRetry = profile.source == IdentitySource.Official ||
                mutable.value.identities.any { it.id == profileId && it.renewable }
            if (!canRetry || !error.credentialRejected()) throw error
            verify(profile)
            val refreshed = stored { repository.token(profile) } ?: throw InputFailure("unauthorized")
            backend.request(profile, "PATCH", "/v0/devices/${queryValue(deviceId)}",
                body = buildJsonObject { put("display_name", name) }, token = refreshed)
        }
        val updated = readDevices(profileId, buildJsonObject { put("items", JsonArray(listOf(response))) }).single()
        if (updated.id != deviceId || updated.name != name) throw InputFailure("invalid_response")
        val devices = server.devices.map { if (it.profileId == profileId && it.id == deviceId) updated else it }
        updateDevices(profile, server.copy(devices = devices))
        mutable.value = mutable.value.copy(message = "设备已在此账号重命名。")
    }

    fun expireIdentities() = act(clearFeedback = false) { reconcile() }

    fun logout() = act(start = CoroutineStart.UNDISPATCHED) {
        val profile = mutable.value.selected ?: return@act
        var remoteFailure: Notice? = null
        var localFailure: Notice? = null
        var retired = false
        var pending = false
        try {
            var session = stored { repository.session(profile) }
            if (session?.refresh != null && (session.expiry ?: 0) <= nowMillis() / 1000) {
                try { verify(profile); session = stored { repository.session(profile) } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* 离线或访问令牌过期时，仍尝试用刷新凭据撤销。 */ }
            }
            val revocation = retire(profile, session?.refresh)
            retired = true
            pending = revocation == "pending"
            if (revocation == null) session?.let { saved ->
                if (saved.refresh != null) backend.request(profile, "POST", "/v0/auth/revoke",
                    body = buildJsonObject { put("refresh_token", saved.refresh) })
                else backend.request(profile, "POST", "/v0/auth/logout", token = saved.access)
            }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: Exception) { remoteFailure = noticeFor(error)
        } finally {
            // 页面取消不能跳过远端撤销尝试和本地密钥清理。
            withContext(NonCancellable) {
                if (!retired) {
                    try { pending = retire(profile, stored { repository.session(profile)?.refresh }) == "pending"; retired = true
                    } catch (error: Exception) {
                        if (remoteFailure == null) remoteFailure = noticeFor(error)
                    }
                }

                suspend fun attemptLocalCleanup(action: suspend () -> Unit) {
                    try { action()
                    } catch (_: Exception) {
                        if (localFailure == null) localFailure = noticeForCode("io")
                    }
                }

                for (key in listOf(
                    profile.tokenKey,
                    profile.passwordKey,
                    "expiry-${profile.id}",
                    "login-time-${profile.id}",
                )) {
                    attemptLocalCleanup { stored { secrets.delete(key) } }
                }
                if (profile.source == IdentitySource.Official) attemptLocalCleanup { stored { secrets.delete(profile.deviceCacheKey) } }
                val wasPinned = mutable.value.pinnedIdentityId == profile.id
                if (wasPinned) attemptLocalCleanup { stored { repository.pinIdentity(null) } }

                val current = mutable.value
                val message = when {
                    localFailure != null && remoteFailure != null ->
                        "本地凭据清理未完整完成；服务器撤销未确认，请查看诊断代码。"
                    localFailure != null && pending ->
                        "本地凭据清理未完整完成；服务器撤销仍在处理中，请查看诊断代码。"
                    localFailure != null ->
                        "本地凭据清理未完整完成，当前账号已从此设备退出，请查看诊断代码。"
                    remoteFailure != null -> "本地账号凭据已清除；服务器撤销失败，请查看诊断代码。"
                    pending -> "本机注册与授权已关闭；服务器撤销处理中。"
                    retired -> "本地账号已退出，注册与会话已关闭。"
                    else -> "本地账号凭据已清除；服务器撤销结果未确认。"
                }
                val notice = localFailure?.copy(remoteCode = remoteFailure?.code) ?: remoteFailure
                mutable.value = current.copy(
                    identities = current.identities.map {
                        if (it.id == profile.id) it.copy(status = IdentityStatus.SignedOut) else it
                    },
                    storedProfileIds = current.storedProfileIds - profile.id,
                    pinnedIdentityId = current.pinnedIdentityId.takeUnless { it == profile.id },
                    controls = current.controls - profile.id,
                    servers = current.servers - profile.id,
                    identityMessage = if (wasPinned) "置顶身份已失效或退出，已恢复自动选择。" else current.identityMessage,
                    passwordDisplayRevision = current.passwordDisplayRevision + 1,
                    notice = notice,
                    message = message,
                )
            }
        }
    }

    /** 仅在“我的”显式请求时读取当前展示身份的凭据；密码不进入共享 AccountState。 */
    fun loadDisplayedPassword(
        identityId: String,
        expectedRevision: Long,
        onResult: (PasswordDisplayResult) -> Unit,
    ): Job = scope.launch {
        val snapshot = mutable.value
        val identity = snapshot.displayIdentity
        val result = when {
            snapshot.passwordDisplayRevision != expectedRevision || identity == null || identity.id != identityId || !identity.validAt(nowMillis() / 1000) ->
                PasswordDisplayResult.Unavailable
            identity.source == IdentitySource.Tailscale -> PasswordDisplayResult.NoPassword
            else -> {
                val profile = snapshot.profiles.firstOrNull { it.id == identity.id && it.source == identity.source }
                if (profile == null) PasswordDisplayResult.Unavailable else try {
                    stored { repository.password(profile) }?.let { PasswordDisplayResult.Saved(it) } ?: PasswordDisplayResult.NotSaved
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    PasswordDisplayResult.Unavailable
                }
            }
        }
        val latest = mutable.value
        val stillCurrent = latest.passwordDisplayRevision == expectedRevision &&
            latest.displayIdentity?.let { it.id == identityId && it.validAt(nowMillis() / 1000) } == true
        onResult(if (stillCurrent) result else PasswordDisplayResult.Unavailable)
    }

    private suspend fun verify(profile: ServerProfile) {
        var persistent = profile.source == IdentitySource.Official
        var hadSavedSession = false
        try {
            val saved = stored { repository.session(profile) } ?: throw InputFailure("unauthorized")
            hadSavedSession = true
            persistent = persistent || saved.refresh != null
            val session = backend.verifySession(profile, saved, nowMillis() / 1000)
            if (persistent && (saved.accountId == null || session.access != saved.access || session.refresh != saved.refresh ||
                    session.expiry != saved.expiry || session.refreshAfter != saved.refreshAfter || session.username != saved.username))
                stored { secrets.write(profile.tokenKey, session.encode(profile)) }
            accept(requireNotNull(session.identity(profile)))
            // 账号验证成功不代表旧的设备登记也已恢复，控制面错误等下一份有效快照清除。
            if (mutable.value.servers[profile.id]?.notice?.code == "account_offline") setServerNotice(profile, null)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (error.credentialRejected()) {
                if (persistent) {
                    if (hadSavedSession) {
                        try { retire(profile) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { }
                        stored { repository.clearToken(profile); secrets.delete(profile.deviceCacheKey) }
                    } else {
                        stored { secrets.delete(profile.deviceCacheKey) }
                    }
                }
                invalidate(profile.id, IdentityStatus.Expired, clearStored = persistent)
                setServerNotice(profile, noticeForCode("unauthorized"))
            } else {
                val notice = noticeFor(error)
                if (persistent) mutable.value = mutable.value.copy(identities = mutable.value.identities.map {
                    if (it.id == profile.id) it.copy(status = IdentityStatus.Offline) else it
                })
                setServerNotice(profile, if (persistent && notice.code in setOf("timeout", "unavailable", "rate_limited", "io", "store_unavailable"))
                    Notice("account_offline", "暂时离线，网络恢复后会自动验证账号。", notice.code) else notice)
            }
            throw error
        }
    }

    private fun setServerNotice(profile: ServerProfile, notice: Notice?) {
        val previous = mutable.value.servers[profile.id] ?: ServerSnapshot()
        mutable.value = mutable.value.copy(servers = mutable.value.servers + (profile.id to previous.copy(notice = notice)))
    }

    private suspend fun refreshServer(profile: ServerProfile) {
        if (profile.id in mutable.value.pausedProfileIds) return
        try {
            var token = stored { repository.token(profile) } ?: throw InputFailure("unauthorized")
            var identity = mutable.value.identities.firstOrNull { it.id == profile.id && it.validAt(nowMillis() / 1000) }
                ?: throw InputFailure("unauthorized")
            val registered = try {
                control.ensure(profile, token, identity, mutable.value.localDevice ?: localDevice)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                if (!error.credentialRejected() || (!identity.renewable && profile.source != IdentitySource.Official)) throw error
                // 若访问令牌恰在验证与设备登记之间过期，先续期再重登一次设备。
                verify(profile)
                token = stored { repository.token(profile) } ?: throw InputFailure("unauthorized")
                identity = mutable.value.identities.firstOrNull { it.id == profile.id && it.validAt(nowMillis() / 1000) }
                    ?: throw InputFailure("unauthorized")
                control.ensure(profile, token, identity, mutable.value.localDevice ?: localDevice)
            }
            val previousControl = mutable.value.controls[profile.id]
            if (previousControl != null && !registered.sameRegistration(previousControl)) throw InputFailure("identity_changed")
            mutable.value = mutable.value.copy(controls = mutable.value.controls + (profile.id to registered))
            val previous = mutable.value.servers[profile.id]
            val devices = refreshLoadedDevices(profile.id, previous)
            val snapshot = control.sessions(profile, registered)
            updateDevices(profile, devices.copy(loadedAt = nowMillis(), notice = snapshot.notice))
            mutable.value = mutable.value.copy(controls = mutable.value.controls + (profile.id to snapshot))
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: Exception) {
            val notice = noticeFor(error)
            if (profile.source != IdentitySource.Official && error.credentialRejected() &&
                mutable.value.identities.none { it.id == profile.id && it.renewable }) {
                invalidate(profile.id, IdentityStatus.Expired)
            } else if (notice.code in setOf("identity_changed", "source_mismatch", "unauthorized", "permission_denied")) {
                val previous = mutable.value.controls[profile.id]
                if (previous != null) mutable.value = mutable.value.copy(controls = mutable.value.controls +
                    (profile.id to previous.copy(notice = notice, sessions = emptyList())))
            }
            setServerNotice(profile, notice)
        }
    }

    private suspend fun updateDevices(profile: ServerProfile, snapshot: ServerSnapshot) {
        if (profile.source == IdentitySource.Official) {
            val identity = mutable.value.officialIdentity ?: throw InputFailure("unauthorized")
            stored { saveDeviceCache(secrets, profile, identity, snapshot) }
        }
        mutable.value = mutable.value.copy(servers = mutable.value.servers + (profile.id to snapshot))
    }

    /** 借用现有控制面时钟。每 20 秒最多一轮列表读取，慢请求不占用账号锁或阻塞会话轮询。 */
    internal fun refreshDeviceStatusIfDue() {
        if (deviceRefresh?.isActive == true || mutable.value.busy) return
        val now = nowMillis()
        nextDeviceRead.entries.removeAll { (key, until) -> key.profile !in mutable.value.controls || until - now !in 1L..60_000L }
        val due = mutable.value.servers.filterValues { server ->
            server.notice == null && server.loadedAt != null && now - server.loadedAt >= 20_000L
        }
        if (due.isEmpty()) return
        deviceRefresh = scope.launch {
            for ((id, before) in due) {
                val owner = mutable.value.controls[id] ?: continue
                val key = DeviceReadKey(id, owner.accountId, owner.instanceId, owner.deviceId, owner.expiresAt)
                if (key in nextDeviceRead) continue
                // 登录、撤销、改名、翻页或完整刷新都会替换原快照，旧响应不能覆盖新状态。
                fun current(state: AccountState): Boolean {
                    val registration = state.controls[id] ?: return false
                    val at = nowMillis() / 1000
                    return !state.busy && state.servers[id] === before && registration.sameRegistration(owner) &&
                        registration.expiresAt == owner.expiresAt && registration.notice == null &&
                        registration.usableAt(at) && state.routeAllowed(id, at)
                }
                if (!current(mutable.value)) continue
                // 即使账号操作使本次响应作废，也不能在下个 4 秒周期立即重发。
                nextDeviceRead[key] = nowMillis() + 20_000L
                val refreshed = try {
                    refreshLoadedDevices(id, before) { current(mutable.value) }.copy(loadedAt = nowMillis())
                } catch (cancelled: CancellationException) { throw cancelled
                } catch (error: Exception) {
                    // 限流、离线等失败保留旧租约，等待正常账号刷新，避免每次控制面轮询重试。
                    val notice = noticeFor(error)
                    if (notice.code == "rate_limited") nextDeviceRead[key] = nowMillis() + 60_000L
                    before.copy(notice = notice)
                }
                val latest = mutable.value
                if (current(latest)) mutable.compareAndSet(latest, latest.copy(servers = latest.servers + (id to refreshed)))
            }
        }
    }

    private suspend fun refreshLoadedDevices(profileId: String, previous: ServerSnapshot?, stillCurrent: () -> Boolean = { true }): ServerSnapshot {
        var refreshed = control.devices(profileId)
        if (previous == null) return refreshed
        val cursors = mutableSetOf<String>()
        while (refreshed.devices.size < previous.devices.size) {
            val cursor = refreshed.nextCursor?.takeIf(cursors::add) ?: break
            if (!stillCurrent()) break
            val page = control.devices(profileId, cursor)
            val devices = (refreshed.devices + page.devices).distinctBy { it.id }
            val grew = devices.size > refreshed.devices.size
            refreshed = refreshed.copy(devices = devices, nextCursor = page.nextCursor)
            if (!grew) break
        }
        return refreshed.copy(latency = previous.latency)
    }

    fun configureDevice(name: String, platform: String) = act {
        val device = LocalDevice(name, platform).checked()
        stored { deviceRepository.save(device) }
        mutable.value = mutable.value.copy(localDevice = device, message = "本机注册信息已保存。")
    }

    /** 只读取引擎内存快照；网络邮箱轮询和租约续期由 core 管理。 */
    fun refreshControls(profileId: String? = null) = act(clearFeedback = false) {
        for (profile in mutable.value.profiles) {
            if (profileId != null && profileId != profile.id) continue
            val previous = mutable.value.controls[profile.id] ?: continue
            val identity = mutable.value.identities.singleOrNull { it.id == profile.id && it.accountId == previous.accountId && it.source == previous.source } ?: continue
            // 离线账号由已有的后台恢复任务限速重试，避免每次读取控制面都发网络请求。
            if (identity.status == IdentityStatus.Offline || profile.id in mutable.value.pausedProfileIds) continue
            val renewable = profile.source == IdentitySource.Official || identity.renewable
            try {
                val snapshot = control.sessions(profile, previous)
                if (renewable && (!snapshot.registered || snapshot.notice?.code == "unauthorized")) {
                    recoverControl(profile)
                } else {
                    mutable.value = mutable.value.copy(controls = mutable.value.controls + (profile.id to snapshot))
                }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                if (renewable && error.credentialRejected()) {
                    recoverControl(profile)
                } else {
                    val notice = noticeFor(error)
                    mutable.value = mutable.value.copy(controls = mutable.value.controls[profile.id]?.let {
                        mutable.value.controls + (profile.id to it.copy(notice = notice))
                    } ?: mutable.value.controls)
                    setServerNotice(profile, notice)
                    if (profile.source != IdentitySource.Official && error.credentialRejected() &&
                        mutable.value.identities.none { it.id == profile.id && it.renewable }) {
                        invalidate(profile.id, IdentityStatus.Expired)
                    }
                }
            }
        }
    }

    private suspend fun recoverControl(profile: ServerProfile) {
        try {
            verify(profile)
            refreshServer(profile)
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (_: Exception) { /* verify 已按离线/失效分类并更新对应状态。 */ }
    }

    fun revokeDevice(profileId: String, deviceId: String) = act {
        val profile = mutable.value.profiles.first { it.id == profileId }
        val result = control.client.request("revoke", profileId) { put("device_id", deviceId) }
        if (!result.flag("revoked")) throw InputFailure("invalid_response")
        if (mutable.value.controls[profileId]?.deviceId == deviceId) {
            stored {
                repository.pauseRegistration(profile, true)
                if (profile.source == IdentitySource.Official) secrets.delete(profile.deviceCacheKey)
            }
            mutable.value = mutable.value.copy(pausedProfileIds = mutable.value.pausedProfileIds + profileId, controls = mutable.value.controls - profileId, servers = mutable.value.servers - profileId)
        } else {
            val devices = control.devices(profileId)
            updateDevices(profile, devices.copy(loadedAt = nowMillis(), latency = mutable.value.servers[profileId]?.latency))
        }
        mutable.value = mutable.value.copy(message = if (result.text("remote_revocation") == "pending")
            "本机注册与授权已关闭，服务器撤销处理中。" else "服务器已确认撤销此设备。")
    }

    fun updateTailscale(identity: LoginIdentity?) {
        tailscaleVerified = true
        mutable.value = mutable.value.copy(identities = mutable.value.identities.filterNot { it.source == IdentitySource.Tailscale } + listOfNotNull(identity))
        if (identity == null && mutable.value.pinnedIdentityId == TAILSCALE_IDENTITY) {
            scope.launch { stored { repository.pinIdentity(null) } }
            mutable.value = mutable.value.copy(pinnedIdentityId = null, identityMessage = "Tailscale 身份已失效，已恢复自动选择。")
        }
    }

    private suspend fun resumeRegistration(profile: ServerProfile) {
        stored { repository.pauseRegistration(profile, false) }
        mutable.value = mutable.value.copy(pausedProfileIds = mutable.value.pausedProfileIds - profile.id)
    }

    private suspend fun retire(profile: ServerProfile, refresh: String? = null): String? {
        val reply = control.client.request("logout", profile.id) { refresh?.let { put("refresh_token", it) } }
        if (!reply.flag("logged_out")) throw InputFailure("invalid_response")
        mutable.value = mutable.value.copy(controls = mutable.value.controls - profile.id, servers = mutable.value.servers - profile.id)
        return reply.text("remote_revocation")
    }

    private fun accept(identity: LoginIdentity) {
        val current = mutable.value
        val switched = current.identities.any { it.id == identity.id && (it.accountId != identity.accountId || it.source != identity.source) }
        mutable.value = current.copy(identities = current.identities.filterNot { it.id == identity.id } + identity,
            servers = if (switched) current.servers - identity.id else current.servers,
            controls = if (switched) current.controls - identity.id else current.controls,
            storedProfileIds = current.storedProfileIds + identity.id, now = nowMillis() / 1000)
    }

    private suspend fun invalidate(id: String, status: IdentityStatus, clearStored: Boolean = false) {
        mutable.value = mutable.value.copy(
            identities = mutable.value.identities.map { if (it.id == id) it.copy(status = status) else it },
            storedProfileIds = if (clearStored) mutable.value.storedProfileIds - id else mutable.value.storedProfileIds,
            servers = mutable.value.servers - id, controls = mutable.value.controls - id,
        )
        if (mutable.value.pinnedIdentityId == id) {
            stored { repository.pinIdentity(null) }
            mutable.value = mutable.value.copy(pinnedIdentityId = null, identityMessage = "置顶身份已失效或退出，已恢复自动选择。")
        }
    }

    private suspend fun reconcile() {
        val before = IdentitySelection(mutable.value.identities, mutable.value.pinnedIdentityId)
        if (restorationPending && before.identities.isEmpty() && mutable.value.storedProfileIds.isNotEmpty()) return
        val after = before.reconciled(nowMillis() / 1000).let {
            val pendingOfficial = mutable.value.officialStored && mutable.value.profiles.any { p -> p.id == before.pinnedId && p.source == IdentitySource.Official }
            if ((!tailscaleVerified && before.pinnedId == TAILSCALE_IDENTITY) || pendingOfficial) it.copy(pinnedId = before.pinnedId) else it
        }
        for (identity in before.identities.filter { it.status == IdentityStatus.Valid && !it.rememberedAt(nowMillis() / 1000) }) {
            mutable.value.profiles.firstOrNull { it.id == identity.id }?.let { profile ->
                try { retire(profile)
                } catch (cancelled: CancellationException) { throw cancelled
                } catch (error: Exception) { mutable.value = mutable.value.copy(notice = noticeFor(error)) }
            }
        }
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
