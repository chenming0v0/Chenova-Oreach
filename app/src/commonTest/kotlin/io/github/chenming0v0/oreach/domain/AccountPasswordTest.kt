// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.SecretStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AccountPasswordTest {
    private class MemorySecrets : SecretStore {
        val values = mutableMapOf<String, String>()
        val reads = mutableListOf<String>()
        override fun read(key: String): String? { reads += key; return values[key] }
        override fun write(key: String, value: String) { values[key] = value }
        override fun delete(key: String) { values.remove(key) }
    }

    private class Backend : EnginePort {
        var loginResponse = LOGIN
        var rejectLogout = false
        var retireFailureCode: String? = null
        private val registered = mutableMapOf<String, String>()

        override suspend fun request(operation: String, payload: String): String {
            val request = parseObject(payload)
            if (operation == "info") return CONTROL_INFO
            if (operation == "control_plane") {
                val profileId = request.text("profile_id").orEmpty()
                return when (request.text("op")) {
                    "logout" -> {
                        retireFailureCode?.let { throw InputFailure(it) }
                        if (rejectLogout) error("unexpected logout") else """{"logged_out":true}"""
                    }
                    "status" -> registered[profileId] ?: throw InputFailure("unauthorized")
                    "register" -> {
                        val source = request["source"] as JsonObject
                        val profile = ServerProfile(source.requiredText("profile_id"), "测试服务器", source.requiredText("url"))
                        controlProfileJson(profile, account="test-account", username="account-user")
                            .also { registered[profile.id] = it }
                    }
                    "sessions" -> """{"items":[]}"""
                    "list" -> """{"items":[{"device_id":"$CONTROL_PEER","display_name":"远端设备","platform":"windows","online":true,"accepting_sessions":true,"lease_expires_at":4102444800}]}"""
                    else -> error("unsupported control operation")
                }
            }
            assertEquals("backend", operation)
            return when (request.text("path")) {
                "/v0/auth/login" -> loginResponse
                "/v0/account" -> """{"username":"legacy-user","account_id":"legacy-account"}"""
                "/v0/auth/logout" -> "{}"
                else -> error("unsupported backend operation")
            }
        }
        override fun shutdown() = Unit
    }

    @Test
    fun displayReadsOnlyTheCurrentlyPinnedProfilePassword() = runTest {
        val secrets = MemorySecrets()
        val official = ServerProfile("official", "官方服务", "https://official.example")
        val engine = Backend()
        val store = AccountStore(engine, secrets, this, StandardTestDispatcher(testScheduler), { 1_000_000 }, official)
        store.load(); advanceUntilIdle()
        store.saveProfile("家里", "https://home.example", "", "", false); advanceUntilIdle()
        val selfHosted = store.state.value.selected!!
        store.login("self-user", "self-profile-secret"); advanceUntilIdle()
        store.select(official); advanceUntilIdle()
        store.login("official-user", "official-profile-secret"); advanceUntilIdle()

        assertEquals(official.id, store.state.value.displayIdentity?.id)
        assertFalse(secrets.reads.contains(official.passwordKey))
        assertFalse(store.state.value.toString().contains("official-profile-secret"))
        var result: PasswordDisplayResult? = null
        store.loadDisplayedPassword(official.id, store.state.value.passwordDisplayRevision) { result = it }
        advanceUntilIdle()
        assertEquals("official-profile-secret", (result as PasswordDisplayResult.Saved).value)

        store.pinIdentity(selfHosted.id); advanceUntilIdle()
        secrets.reads.clear()
        result = null
        store.loadDisplayedPassword(selfHosted.id, store.state.value.passwordDisplayRevision) { result = it }
        advanceUntilIdle()
        assertEquals("self-profile-secret", (result as PasswordDisplayResult.Saved).value)
        assertTrue(secrets.reads.contains(selfHosted.passwordKey))
        assertFalse(secrets.reads.contains(official.passwordKey))
    }

    @Test
    fun tailscaleAndLegacyTokenOnlyProfilesHaveExplicitPasswordStates() = runTest {
        val secrets = MemorySecrets()
        val profile = ServerProfile("legacy", "旧服务器", "https://legacy.example")
        val repository = ProfileRepository(secrets)
        repository.save(listOf(profile))
        repository.select(profile.id)
        repository.saveToken(profile, "legacy-token")
        repository.saveExpiry(profile, 4_102_444_800)
        val store = AccountStore(Backend(), secrets, this, StandardTestDispatcher(testScheduler), { 1_000_000 })
        store.load(); advanceUntilIdle(); store.refreshAccounts(); advanceUntilIdle()
        var result: PasswordDisplayResult? = null
        store.loadDisplayedPassword(profile.id, store.state.value.passwordDisplayRevision) { result = it }
        advanceUntilIdle()
        assertEquals(PasswordDisplayResult.NotSaved, result)

        store.updateTailscale(LoginIdentity(TAILSCALE_IDENTITY, IdentitySource.Tailscale, "Tailnet", "person@example.test", "", 50))
        store.pinIdentity(TAILSCALE_IDENTITY); advanceUntilIdle()
        secrets.reads.clear()
        result = null
        store.loadDisplayedPassword(TAILSCALE_IDENTITY, store.state.value.passwordDisplayRevision) { result = it }
        advanceUntilIdle()
        assertEquals(PasswordDisplayResult.NoPassword, result)
        assertFalse(secrets.reads.contains(profile.passwordKey))
    }

    @Test
    fun editingAnUnauthenticatedProfileDoesNotAttemptSessionRevocation() = runTest {
        val secrets = MemorySecrets()
        val engine = Backend().apply { rejectLogout = true }
        val store = AccountStore(engine, secrets, this, StandardTestDispatcher(testScheduler))
        store.saveProfile("甲", "https://a.example", "", "", false); advanceUntilIdle()
        val profile = store.state.value.selected!!
        store.saveProfile("甲", "https://a-new.example", "", "", false, profile.id); advanceUntilIdle()
        assertEquals("https://a-new.example", store.state.value.profiles.single().url)
        assertNull(store.state.value.notice)
    }

    @Test
    fun changingTrustClearsOnlyThatProfilePassword() = runTest {
        val secrets = MemorySecrets()
        val store = AccountStore(Backend(), secrets, this, StandardTestDispatcher(testScheduler))
        store.saveProfile("甲", "https://a.example", "", "", false); advanceUntilIdle()
        val a = store.state.value.selected!!
        store.login("user-a", "secret-a"); advanceUntilIdle()
        val pinA = "aa".repeat(32)
        val pinB = "bb".repeat(32)
        store.saveProfile("乙", "https://b.example", pinA, "", true); advanceUntilIdle()
        val b = store.state.value.selected!!
        store.login("user-b", "secret-b"); advanceUntilIdle()

        store.saveProfile("乙", "https://b.example", pinB, "", true, b.id); advanceUntilIdle()
        assertNull(secrets.values[b.tokenKey])
        assertNull(secrets.values[b.passwordKey])
        assertEquals("secret-a", secrets.values[a.passwordKey])
        assertEquals("test-token", secrets.values[a.tokenKey])
    }

    @Test
    fun editingServerAddressClearsItsCredentialsAndPreservesOtherProfiles() = runTest {
        val secrets = MemorySecrets()
        val store = AccountStore(Backend(), secrets, this, StandardTestDispatcher(testScheduler))
        store.saveProfile("甲", "https://a.example", "", "", false); advanceUntilIdle()
        val a = store.state.value.selected!!
        store.login("user-a", "secret-a"); advanceUntilIdle()
        store.saveProfile("乙", "https://b.example", "", "", false); advanceUntilIdle()
        val b = store.state.value.selected!!
        store.login("user-b", "secret-b"); advanceUntilIdle()

        store.saveProfile("乙", "https://b-new.example", "", "", false, b.id); advanceUntilIdle()
        assertEquals("https://b-new.example", store.state.value.profiles.first { it.id == b.id }.url)
        assertNull(secrets.values[b.tokenKey])
        assertNull(secrets.values[b.passwordKey])
        assertEquals("secret-a", secrets.values[a.passwordKey])
        assertEquals("test-token", secrets.values[a.tokenKey])
    }

    @Test
    fun removeSelectedProfileClearsOnlyItsSavedPassword() = runTest {
        val secrets = MemorySecrets()
        val store = AccountStore(Backend(), secrets, this, StandardTestDispatcher(testScheduler))
        store.saveProfile("甲", "https://a.example", "", "", false); advanceUntilIdle()
        val a = store.state.value.selected!!
        store.login("user-a", "secret-a"); advanceUntilIdle()
        store.saveProfile("乙", "https://b.example", "", "", false); advanceUntilIdle()
        val b = store.state.value.selected!!
        store.login("user-b", "secret-b"); advanceUntilIdle()
        store.removeSelected(); advanceUntilIdle()
        assertEquals("secret-a", secrets.values[a.passwordKey])
        assertNull(secrets.values[b.passwordKey])
        assertFalse(store.state.value.profiles.any { it.id == b.id })
        assertTrue(store.state.value.passwordDisplayRevision > 0)
    }

    @Test
    fun cancellingImmediatelyAfterRemoveSelectedStillClearsLocalProfile() = runTest {
        val secrets = MemorySecrets()
        val profile = ServerProfile("cancelled-remove", "待移除服务器", "https://cancelled.example")
        val repository = ProfileRepository(secrets)
        repository.save(listOf(profile))
        repository.select(profile.id)
        repository.saveToken(profile, "cancelled-token")
        repository.savePassword(profile, "cancelled-password")
        repository.saveExpiry(profile, 4_102_444_800)
        repository.saveLoginTime(profile, 999)
        repository.pauseRegistration(profile, true)
        repository.pinIdentity(profile.id)

        val release = CompletableDeferred<Unit>()
        var logoutCalls = 0
        val engine = object : EnginePort {
            override suspend fun request(operation: String, payload: String): String {
                assertEquals("control_plane", operation)
                assertEquals("logout", parseObject(payload).text("op"))
                logoutCalls += 1
                release.await()
                return """{"logged_out":true}"""
            }
            override fun shutdown() = Unit
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val owner = Job()
        val store = AccountStore(engine, secrets, CoroutineScope(dispatcher + owner), dispatcher, { 1_000_000 })
        try {
            store.load(); advanceUntilIdle()
            assertEquals(profile.id, store.state.value.selectedId)
            assertTrue(store.state.value.hasStoredToken)

            store.removeSelected()
            owner.cancel()
            advanceUntilIdle()

            assertEquals(1, logoutCalls)
            assertFalse(secrets.values.containsKey(profile.tokenKey))
            assertFalse(secrets.values.containsKey(profile.passwordKey))
            assertFalse(secrets.values.containsKey("expiry-${profile.id}"))
            assertFalse(secrets.values.containsKey("login-time-${profile.id}"))
            assertFalse(secrets.values.containsKey("registration-paused-${profile.id}"))
            assertFalse(secrets.values.containsKey("display-identity"))
            assertTrue(repository.load().isEmpty())
            assertEquals("", repository.selected())
            assertTrue(store.state.value.profiles.isEmpty())
            assertNull(store.state.value.selectedId)
            assertTrue(store.state.value.storedProfileIds.isEmpty())
            assertTrue(store.state.value.pausedProfileIds.isEmpty())
            assertNull(store.state.value.pinnedIdentityId)
            assertFalse(store.state.value.busy)
        } finally {
            owner.cancel()
        }
    }

    @Test
    fun failedRetireStillRemovesOnlyTheSelectedProfileAndKeepsStableNotice() = runTest {
        val secrets = MemorySecrets()
        val engine = Backend()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = AccountStore(engine, secrets, this, dispatcher)
        store.saveProfile("甲", "https://a.example", "", "", false); advanceUntilIdle()
        val a = store.state.value.selected!!
        store.login("user-a", "secret-a"); advanceUntilIdle()
        store.saveProfile("乙", "https://b.example", "", "", false); advanceUntilIdle()
        val b = store.state.value.selected!!
        store.login("user-b", "secret-b"); advanceUntilIdle()

        val repository = ProfileRepository(secrets)
        repository.pauseRegistration(b, true)
        store.load(); advanceUntilIdle()
        store.refreshAccounts(); advanceUntilIdle()
        assertTrue(store.state.value.pausedProfileIds.contains(b.id))
        assertTrue(store.state.value.identities.any { it.id == b.id })
        store.pinIdentity(b.id); advanceUntilIdle()
        val retainedServer = store.state.value.servers[a.id]
        val retainedLoginTime = secrets.values["login-time-${a.id}"]

        engine.retireFailureCode = "timeout"
        store.removeSelected(); advanceUntilIdle()

        assertNull(secrets.values[b.tokenKey])
        assertNull(secrets.values[b.passwordKey])
        assertNull(secrets.values["expiry-${b.id}"])
        assertNull(secrets.values["login-time-${b.id}"])
        assertNull(secrets.values["registration-paused-${b.id}"])
        assertNull(secrets.values["display-identity"])
        assertEquals("test-token", secrets.values[a.tokenKey])
        assertEquals("secret-a", secrets.values[a.passwordKey])
        assertEquals(4_102_444_800L.toString(), secrets.values["expiry-${a.id}"])
        assertEquals(retainedLoginTime, secrets.values["login-time-${a.id}"])
        assertTrue(ProfileRepository(secrets).load().any { it.id == a.id })
        assertFalse(ProfileRepository(secrets).load().any { it.id == b.id })
        assertEquals(a.id, ProfileRepository(secrets).selected())

        assertEquals(listOf(a), store.state.value.profiles)
        assertEquals(a.id, store.state.value.selectedId)
        assertFalse(store.state.value.identities.any { it.id == b.id })
        assertTrue(store.state.value.identities.any { it.id == a.id })
        assertEquals(setOf(a.id), store.state.value.storedProfileIds)
        assertFalse(store.state.value.pausedProfileIds.contains(b.id))
        assertNull(store.state.value.pinnedIdentityId)
        assertTrue(store.state.value.identityMessage.orEmpty().contains("恢复自动选择"))
        assertFalse(store.state.value.controls.containsKey(b.id))
        assertFalse(store.state.value.servers.containsKey(b.id))
        assertEquals(retainedServer, store.state.value.servers[a.id])
        assertEquals("timeout", store.state.value.notice?.code)
        assertEquals("请求超时，请检查双方网络、防火墙和邀请有效期后重试。", store.state.value.notice?.message)
        assertTrue(store.state.value.message.orEmpty().contains("远端撤销未确认"))
    }

    @Test
    fun failedRetireRemovesOnlySelectedProfileFromPopulatedControlAndServerMaps() = runTest {
        val secrets = MemorySecrets()
        val engine = Backend()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = AccountStore(engine, secrets, this, dispatcher, { 1_000_000 },
            localDevice = LocalDevice("测试电脑", "windows"))
        store.saveProfile("甲", "https://a.example", "", "", false); advanceUntilIdle()
        val a = store.state.value.selected!!
        store.login("user-a", "secret-a"); advanceUntilIdle()
        store.saveProfile("乙", "https://b.example", "", "", false); advanceUntilIdle()
        val b = store.state.value.selected!!
        store.login("user-b", "secret-b"); advanceUntilIdle()

        val before = store.state.value
        assertEquals(setOf(a.id, b.id), before.controls.keys)
        assertEquals(setOf(a.id, b.id), before.servers.keys)
        val retainedIdentity = before.identities.single { it.id == a.id }
        val removedIdentity = before.identities.single { it.id == b.id }
        val retainedControl = before.controls.getValue(a.id)
        val removedControl = before.controls.getValue(b.id)
        val retainedServer = before.servers.getValue(a.id)
        val removedServer = before.servers.getValue(b.id)
        assertTrue(retainedControl.registered)
        assertTrue(removedControl.registered)
        assertTrue(retainedServer.devices.isNotEmpty())
        assertTrue(removedServer.devices.isNotEmpty())

        store.pinIdentity(b.id); advanceUntilIdle()
        assertEquals(b.id, store.state.value.pinnedIdentityId)
        val retainedLoginTime = secrets.values["login-time-${a.id}"]
        engine.retireFailureCode = "timeout"
        store.removeSelected(); advanceUntilIdle()

        val after = store.state.value
        assertEquals(listOf(a), after.profiles)
        assertEquals(a.id, after.selectedId)
        assertEquals(listOf(retainedIdentity), after.identities)
        assertFalse(after.identities.contains(removedIdentity))
        assertEquals(setOf(a.id), after.storedProfileIds)
        assertEquals(setOf(a.id), after.controls.keys)
        assertEquals(setOf(a.id), after.servers.keys)
        assertEquals(retainedControl, after.controls[a.id])
        assertEquals(retainedServer, after.servers[a.id])
        assertNull(after.controls[b.id])
        assertNull(after.servers[b.id])
        assertEquals("test-token", secrets.values[a.tokenKey])
        assertEquals("secret-a", secrets.values[a.passwordKey])
        assertEquals("4102444800", secrets.values["expiry-${a.id}"])
        assertEquals(retainedLoginTime, secrets.values["login-time-${a.id}"])
        assertNull(secrets.values[b.tokenKey])
        assertNull(secrets.values[b.passwordKey])
        assertNull(secrets.values["expiry-${b.id}"])
        assertNull(secrets.values["login-time-${b.id}"])
        assertEquals(listOf(a), ProfileRepository(secrets).load())
        assertEquals(a.id, ProfileRepository(secrets).selected())
        assertNull(after.pinnedIdentityId)
        assertNull(secrets.values["display-identity"])
        assertEquals("timeout", after.notice?.code)
        assertEquals("请求超时，请检查双方网络、防火墙和邀请有效期后重试。", after.notice?.message)
        assertTrue(after.message.orEmpty().contains("远端撤销未确认"))
    }

    companion object {
        private const val LOGIN = """{"access_token":"test-token","token_type":"Bearer","expires_at":4102444800,"account":{"username":"account-user","account_id":"test-account"}}"""
    }
}
