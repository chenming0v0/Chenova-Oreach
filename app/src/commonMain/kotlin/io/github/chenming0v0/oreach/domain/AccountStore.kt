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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class AccountState(
    val profiles: List<ServerProfile> = emptyList(),
    val selectedId: String? = null,
    val username: String? = null,
    val accountId: String? = null,
    val hasStoredToken: Boolean = false,
    val busy: Boolean = false,
    val notice: Notice? = null,
    val message: String? = null,
) {
    val selected: ServerProfile? get() = profiles.firstOrNull { it.id == selectedId }
}

class AccountStore(
    private val engine: EnginePort,
    secrets: SecretStore,
    private val scope: CoroutineScope,
    private val storageDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val repository = ProfileRepository(secrets)
    private val mutable = MutableStateFlow(AccountState())
    val state = mutable.asStateFlow()

    fun load() = act {
        val profiles = stored { repository.load() }
        val selected = stored { repository.selected() }.let { id -> profiles.firstOrNull { it.id == id } }
            ?: profiles.firstOrNull()
        mutable.value = AccountState(
            profiles = profiles, selectedId = selected?.id, busy = true,
            hasStoredToken = selected != null && stored { repository.token(selected) } != null,
        )
    }

    fun select(profile: ServerProfile) = act {
        stored { repository.select(profile.id) }
        mutable.value = mutable.value.copy(
            selectedId = profile.id, username = null, accountId = null,
            hasStoredToken = stored { repository.token(profile) } != null, message = null,
        )
    }

    fun saveProfile(name: String, url: String, fingerprint: String, certificate: String, trustConfirmed: Boolean) = act {
        val origin = normalizeOrigin(url)
        val pin = normalizeFingerprint(fingerprint)
        if (name.isBlank() || name.length > 80) throw InputFailure("invalid_input")
        val previous = mutable.value.profiles.firstOrNull { it.url == origin }
        if ((pin.isNotEmpty() || previous?.pinned == true) && !trustConfirmed) throw InputFailure("fingerprint")
        if (certificate.isNotBlank() && (pin.isEmpty() || !certificate.trim().startsWith("-----BEGIN CERTIFICATE-----"))) {
            throw InputFailure("invalid_input")
        }
        val profile = ServerProfile(
            id = previous?.id ?: stored { repository.newId() }, name = name.trim(), url = origin,
            fingerprint = pin, certificatePem = certificate.trim(),
        )
        val changedTrust = previous != null && (previous.fingerprint != pin || previous.certificatePem != profile.certificatePem)
        if (changedTrust) stored { repository.clearToken(previous!!) }
        val profiles = mutable.value.profiles.filterNot { it.id == profile.id } + profile
        stored { repository.save(profiles); repository.select(profile.id) }
        mutable.value = mutable.value.copy(
            profiles = profiles, selectedId = profile.id, username = null, accountId = null,
            hasStoredToken = stored { repository.token(profile) } != null,
            message = if (changedTrust) "证书信任配置已更新，请重新登录。" else "服务器配置已保存。",
        )
    }

    fun removeSelected() = act {
        val profile = mutable.value.selected ?: return@act
        stored { repository.clearToken(profile) }
        val remaining = mutable.value.profiles.filterNot { it.id == profile.id }
        stored { repository.save(remaining); repository.select(remaining.firstOrNull()?.id.orEmpty()) }
        val next = remaining.firstOrNull()
        mutable.value = AccountState(
            profiles = remaining, selectedId = next?.id, busy = true,
            hasStoredToken = next != null && stored { repository.token(next) } != null,
            message = "已移除本地配置和令牌。",
        )
    }

    fun login(username: String, password: String) = act {
        val profile = mutable.value.selected ?: throw InputFailure("invalid_input")
        if (username.isBlank() || password.isEmpty()) throw InputFailure("invalid_input")
        // 账号路由与字段跟随 OpenAPI；是否支持由真实后端返回决定。
        val response = backend(profile, "POST", "/v0/auth/login", body = buildJsonObject {
            put("username", username.trim()); put("password", password)
        })
        val token = response.requiredText("access_token")
        if (response.requiredText("token_type") != "Bearer") throw InputFailure("invalid_response")
        val expiresAt = response.integer("expires_at") ?: throw InputFailure("invalid_response")
        if (expiresAt <= Clock.System.now().epochSeconds) throw InputFailure("unauthorized")
        val account = response["account"] as? JsonObject ?: throw InputFailure("invalid_response")
        val accountName = account.requiredText("username")
        val id = account.requiredText("account_id")
        stored { repository.saveToken(profile, token) }
        mutable.value = mutable.value.copy(
            username = accountName, accountId = id, hasStoredToken = true, message = "账号已通过服务器验证。",
        )
    }

    fun verifyAccount() = act {
        val profile = mutable.value.selected ?: throw InputFailure("invalid_input")
        val token = stored { repository.token(profile) } ?: throw InputFailure("unauthorized")
        val response = backend(profile, "GET", "/v0/account", token = token)
        mutable.value = mutable.value.copy(
            username = response.requiredText("username"), accountId = response.requiredText("account_id"),
            hasStoredToken = true, message = "账号会话已通过服务器验证。",
        )
    }

    fun logout() = act(start = CoroutineStart.UNDISPATCHED) {
        val profile = mutable.value.selected ?: return@act
        var remoteFailure: Notice? = null
        try {
            val token = stored { repository.token(profile) }
            if (token != null) backend(profile, "POST", "/v0/auth/logout", token = token)
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: Exception) { remoteFailure = noticeFor(error)
        } finally {
            // 点击退出时即建立清理路径，存储调度或网络等待被取消也清除选定档案的令牌。
            withContext(NonCancellable) {
                stored { repository.clearToken(profile) }
                mutable.value = mutable.value.copy(
                    username = null, accountId = null, hasStoredToken = false,
                    message = "本地令牌已清除；服务器撤销结果未确认。",
                )
            }
        }
        mutable.value = mutable.value.copy(
            notice = remoteFailure,
            message = if (remoteFailure == null) "已退出账号。" else "本地令牌已清除；服务器撤销失败，令牌将按服务端有效期过期。",
        )
    }

    private suspend fun backend(
        profile: ServerProfile, method: String, path: String,
        body: JsonObject? = null, token: String? = null,
    ): JsonObject {
        val raw = engine.request("backend", buildJsonObject {
            put("url", profile.url); put("method", method); put("path", path)
            if (profile.pinned) put("fingerprint", profile.fingerprint)
            if (profile.certificatePem.isNotEmpty()) put("certificate_pem", profile.certificatePem)
            if (body != null) put("body", body)
            if (token != null) put("token", token)
        }.toString())
        val response = if (raw.isBlank() && path == "/v0/auth/logout") buildJsonObject {} else parseObject(raw)
        val error = response["error"]
        if (error != null) {
            val code = (error as? JsonObject)?.text("code") ?: response.text("code") ?: "unavailable"
            throw InputFailure(code.lowercase())
        }
        return response
    }

    private fun act(start: CoroutineStart = CoroutineStart.DEFAULT, block: suspend () -> Unit) {
        if (mutable.value.busy) return
        mutable.value = mutable.value.copy(busy = true, notice = null, message = null)
        scope.launch(start = start) {
            try { block()
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                val notice = noticeFor(error).let {
                    if (it.code == "identity_changed") noticeForCode("fingerprint") else it
                }
                mutable.value = mutable.value.copy(notice = notice, username = null, accountId = null)
            } finally { mutable.value = mutable.value.copy(busy = false) }
        }
    }

    private suspend fun <T> stored(block: () -> T): T = withContext(storageDispatcher) { block() }
}
