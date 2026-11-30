// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.SecretStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AccountStoreTest {
    private class MemorySecrets : SecretStore {
        val values = mutableMapOf<String, String>()
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun delete(key: String) { values.remove(key) }
    }
    private class Backend : EnginePort {
        val requests = mutableListOf<JsonObject>()
        var reply: suspend () -> String = { LOGIN }
        override suspend fun request(operation: String, payload: String): String {
            if (operation == "control_plane") return when (parseObject(payload).text("op")) {
                "logout" -> """{"logged_out":true}"""
                else -> error("unauthorized")
            }
            assertEquals("backend", operation)
            requests += parseObject(payload)
            return reply()
        }
        override fun shutdown() = Unit
    }

    @Test
    fun originsRejectPlaintextCredentialsAndPaths() {
        assertEquals("https://example.com", normalizeOrigin("HTTPS://EXAMPLE.COM:443/"))
        assertEquals("https://[::1]:8443", normalizeOrigin("https://[::1]:8443"))
        listOf("http://host", "https://name:password@host", "https://host/v0", "https://host?token=x", "https://host:65536")
            .forEach { assertFailsWith<InputFailure> { normalizeOrigin(it) } }
    }

    @Test
    fun loginStoresEncryptedProfileCredentialsAndProfilesRemainIsolated() = runTest {
        val secrets = MemorySecrets()
        val engine = Backend()
        val store = AccountStore(engine, secrets, this, StandardTestDispatcher(testScheduler))
        store.saveProfile("甲", "https://a.example", "", "", false); advanceUntilIdle()
        val a = store.state.value.selected!!
        store.login("alice", "test-only-password"); advanceUntilIdle()
        assertEquals("alice", store.state.value.username)
        assertEquals("test-only-token", secrets.values[a.tokenKey])
        assertEquals("test-only-password", secrets.values[a.passwordKey])
        assertFalse(secrets.values["server-profiles"].orEmpty().contains("test-only-password"))
        store.saveProfile("乙", "https://b.example", "", "", false); advanceUntilIdle()
        val b = store.state.value.selected!!
        assertNotEquals(a.tokenKey, b.tokenKey)
        assertNotEquals(a.passwordKey, b.passwordKey)
        assertNull(secrets.values[b.passwordKey])
        assertNull(store.state.value.username)
        assertFalse(store.state.value.hasStoredToken)
        store.select(a); advanceUntilIdle()
        assertTrue(store.state.value.hasStoredToken)
        assertEquals("alice", store.state.value.username)
        assertEquals(a.id, store.state.value.displayIdentity?.id)
    }

    @Test
    fun profileSwitchIsBlockedDuringSlowLogin() = runTest {
        val secrets = MemorySecrets()
        val engine = Backend()
        val store = AccountStore(engine, secrets, this, StandardTestDispatcher(testScheduler))
        store.saveProfile("甲", "https://a.example", "", "", false); advanceUntilIdle()
        val a = store.state.value.selected!!
        store.saveProfile("乙", "https://b.example", "", "", false); advanceUntilIdle()
        val b = store.state.value.selected!!
        store.select(a); advanceUntilIdle()
        val release = CompletableDeferred<Unit>()
        engine.reply = { release.await(); LOGIN }
        store.login("alice", "test-only-password"); runCurrent()
        store.select(b); runCurrent()
        assertEquals(a.id, store.state.value.selectedId)
        release.complete(Unit); advanceUntilIdle()
        assertEquals("test-only-token", secrets.values[a.tokenKey])
        assertNull(secrets.values[b.tokenKey])
    }

    @Test
    fun pinChangeRequiresConfirmationAndClearsExistingToken() = runTest {
        val secrets = MemorySecrets()
        val engine = Backend()
        val store = AccountStore(engine, secrets, this, StandardTestDispatcher(testScheduler))
        val pinA = "aa".repeat(32)
        val pinB = "bb".repeat(32)
        store.saveProfile("甲", "https://a.example", pinA, "", false); advanceUntilIdle()
        assertTrue(store.state.value.profiles.isEmpty())
        store.saveProfile("甲", "https://a.example", pinA, "", true); advanceUntilIdle()
        store.login("alice", "test-only-password"); advanceUntilIdle()
        assertEquals(pinA, engine.requests.last().text("fingerprint"))
        val key = store.state.value.selected!!.tokenKey
        assertEquals("test-only-password", secrets.values[store.state.value.selected!!.passwordKey])
        store.saveProfile("甲", "https://a.example", pinB, "", true); advanceUntilIdle()
        assertNull(secrets.values[key])
        assertNull(secrets.values[store.state.value.selected!!.passwordKey])
        assertFalse(store.state.value.hasStoredToken)
    }

    @Test
    fun invalidLoginDoesNotSaveOrOverwriteProfilePassword() = runTest {
        val secrets = MemorySecrets()
        val engine = Backend()
        val store = AccountStore(engine, secrets, this, StandardTestDispatcher(testScheduler))
        store.saveProfile("甲", "https://a.example", "", "", false); advanceUntilIdle()
        val profile = store.state.value.selected!!
        val repository = ProfileRepository(secrets)
        repository.savePassword(profile, "previous-saved-password")
        engine.reply = { """{"access_token":"bad-token","token_type":"Bearer","expires_at":4102444800,"account":{"username":"alice"}}""" }
        store.login("alice", "attempted-password"); advanceUntilIdle()
        assertEquals("previous-saved-password", secrets.values[profile.passwordKey])
        assertNull(secrets.values[profile.tokenKey])
        engine.reply = { """{"access_token":"bad-token","token_type":"Bearer","expires_at":1,"account":{"username":"alice","account_id":"a"}}""" }
        store.login("alice", "another-attempt"); advanceUntilIdle()
        assertEquals("previous-saved-password", secrets.values[profile.passwordKey])
        assertNull(secrets.values[profile.tokenKey])
        assertNull(store.state.value.username)
    }

    @Test
    fun unsupportedBackendDoesNotAuthenticateAndFailedLogoutClearsLocalToken() = runTest {
        val secrets = MemorySecrets()
        val engine = Backend()
        val store = AccountStore(engine, secrets, this, StandardTestDispatcher(testScheduler))
        store.saveProfile("甲", "https://a.example", "", "", false); advanceUntilIdle()
        engine.reply = { error("unsupported") }
        store.login("alice", "test-only-password"); advanceUntilIdle()
        assertEquals("unsupported", store.state.value.notice?.code)
        assertNull(secrets.values[store.state.value.selected!!.passwordKey])
        assertNull(store.state.value.username)
        engine.reply = { LOGIN }
        store.login("alice", "test-only-password"); advanceUntilIdle()
        val profile = store.state.value.selected!!
        assertEquals("test-only-password", secrets.values[profile.passwordKey])
        engine.reply = { error("timeout") }
        store.logout(); advanceUntilIdle()
        assertNull(secrets.values[profile.passwordKey])
        assertFalse(store.state.value.hasStoredToken)
        assertTrue(store.state.value.message.orEmpty().contains("服务器撤销失败"))
    }

    companion object {
        private const val LOGIN = """{"access_token":"test-only-token","token_type":"Bearer","expires_at":4102444800,"account":{"username":"alice","account_id":"test-account"}}"""
    }
}
