// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.SecretStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class UiTestSecrets : SecretStore {
    val values = mutableMapOf<String, String>()
    override fun read(key: String) = values[key]
    override fun write(key: String, value: String) { values[key] = value }
    override fun delete(key: String) { values.remove(key) }
}

@OptIn(ExperimentalCoroutinesApi::class)
class MultiAccountTest {
    private class Backend : EnginePort {
        val calls = mutableListOf<JsonObject>()
        var invalidOrigin: String? = null
        private val registrations = mutableMapOf<String, JsonObject>()
        override suspend fun request(operation: String, payload: String): String {
            val request = parseObject(payload)
            if (operation == "info") return CONTROL_INFO
            if (operation == "control_plane") {
                val id = request.text("profile_id")
                return when (request.text("op")) {
                    "register" -> {
                        val source = request["source"] as JsonObject
                        val profileId = source.requiredText("profile_id")
                        val suffix = if (source.requiredText("url").contains("a.example")) "a" else "b"
                        val profile = ServerProfile(profileId, suffix, source.requiredText("url"),
                            source = if (profileId == "official") IdentitySource.Official else IdentitySource.SelfHosted)
                        controlProfileJson(profile, "id-$suffix", "user-$suffix").also { registrations[profileId] = parseObject(it) }
                    }
                    "status" -> registrations[id]?.toString() ?: error("unauthorized")
                    "sessions" -> """{"items":[]}"""
                    "list" -> {
                        val suffix = if (registrations[id]?.text("origin")?.contains("a.example") == true) "a" else "b"
                        if (request.text("cursor") == null) """{"items":[{"device_id":"device-$suffix","display_name":"电脑-$suffix","platform":"windows","online":true,"accepting_sessions":true,"lease_expires_at":4000}],"next_cursor":"next+/="}"""
                        else {
                            assertEquals("next+/=", request.text("cursor"))
                            """{"items":[{"device_id":"more-$suffix","display_name":"手机","platform":"android","online":false,"accepting_sessions":false,"lease_expires_at":1}]}"""
                        }
                    }
                    "logout" -> { registrations.remove(id); """{"logged_out":true,"remote_revocation":"pending"}""" }
                    else -> error("unsupported")
                }
            }
            assertEquals("backend", operation)
            calls += request
            val origin = request.requiredText("url")
            val suffix = if (origin.contains("a.example")) "a" else "b"
            return when (request.text("path")) {
                "/v0/auth/login" -> """{"access_token":"token-$suffix","token_type":"Bearer","expires_at":5000,"account":{"username":"user-$suffix","account_id":"id-$suffix"}}"""
                "/v0/account" -> {
                    if (origin == invalidOrigin) throw IllegalStateException("unauthorized")
                    assertEquals("token-$suffix", request.text("token"))
                    """{"username":"user-$suffix","account_id":"id-$suffix"}"""
                }
                "/v0/capabilities" -> """{"features":{"devices":true,"relay":true}}"""
                "/v0/devices" -> {
                    assertEquals("token-$suffix", request.text("token"))
                    """{"items":[{"device_id":"device-$suffix","display_name":"电脑-$suffix","platform":"windows","online":true,"accepting_sessions":true,"lease_expires_at":4000}],"next_cursor":"next+/="}"""
                }
                "/v0/devices?cursor=next%2B%2F%3D" -> """{"items":[{"device_id":"more-$suffix","display_name":"手机","platform":"android","online":false,"accepting_sessions":false,"lease_expires_at":1}]}"""
                "/v0/auth/logout" -> "{}"
                else -> error("unsupported")
            }
        }
        override fun shutdown() = Unit
    }

    @Test fun switchingProfilesKeepsIdentitiesAndRealDevicesIsolated() = runTest {
        val secrets = UiTestSecrets()
        val backend = Backend()
        var now = 1_000_000L
        val store = AccountStore(backend, secrets, this, StandardTestDispatcher(testScheduler), { now }, localDevice = LocalDevice("测试电脑", "windows"))
        store.saveProfile("甲", "https://a.example", "", "", false); advanceUntilIdle()
        val a = store.state.value.selected!!
        store.login("user-a", "password-a"); advanceUntilIdle()
        store.saveProfile("乙", "https://b.example", "", "", false); advanceUntilIdle()
        val b = store.state.value.selected!!
        now += 1000
        store.login("user-b", "password-b"); advanceUntilIdle()
        assertEquals(b.id, store.state.value.displayIdentity?.id)
        assertEquals(setOf("device-a", "device-b"), store.state.value.devices.map { it.id }.toSet())
        assertEquals("password-a", secrets.values[a.passwordKey])
        assertEquals("password-b", secrets.values[b.passwordKey])
        assertFalse(secrets.values["server-profiles"].orEmpty().contains("password-"))
        store.pinIdentity(a.id); advanceUntilIdle()
        store.select(b); advanceUntilIdle()
        assertEquals(a.id, store.state.value.displayIdentity?.id)
        assertEquals("user-b", store.state.value.username)
        store.loadMoreDevices(b.id); advanceUntilIdle()
        assertEquals(3, store.state.value.devices.size)
        store.refreshAccounts(); advanceUntilIdle()
        assertEquals(setOf("device-a", "device-b", "more-b"), store.state.value.devices.map { it.id }.toSet())
        assertEquals("next+/=", store.state.value.servers.getValue(a.id).nextCursor)
        assertNull(store.state.value.servers.getValue(b.id).nextCursor)
        store.logout(); advanceUntilIdle()
        assertEquals("token-a", secrets.values[a.tokenKey])
        assertNull(secrets.values[b.tokenKey])
        assertEquals(listOf("device-a"), store.state.value.devices.map { it.id })
        store.select(a); advanceUntilIdle()
        store.logout(); advanceUntilIdle()
        assertNull(store.state.value.displayIdentity)
        assertNull(store.state.value.pinnedIdentityId)
        assertTrue(store.state.value.identityMessage!!.contains("恢复自动"))
    }

    @Test fun restoredTokensRequireVerificationAndInvalidPinFallsBack() = runTest {
        val secrets = UiTestSecrets()
        val backend = Backend()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val a = ServerProfile("a", "甲", "https://a.example")
        val b = ServerProfile("b", "乙", "https://b.example")
        val repository = ProfileRepository(secrets)
        repository.save(listOf(a, b)); repository.saveToken(a, "token-a"); repository.saveToken(b, "token-b")
        repository.saveLoginTime(a, 20); repository.saveLoginTime(b, 10); repository.pinIdentity(a.id)
        val store = AccountStore(backend, secrets, this, dispatcher, { 1_000_000 }, localDevice = LocalDevice("测试电脑", "windows"))
        store.load(); advanceUntilIdle()
        assertNull(store.state.value.displayIdentity)
        backend.invalidOrigin = a.url
        store.refreshAccounts(); advanceUntilIdle()
        assertEquals(b.id, store.state.value.displayIdentity?.id)
        assertNull(store.state.value.pinnedIdentityId)
        assertEquals("token-a", repository.token(a))
        assertEquals("user-b", store.state.value.identities.single().username)
    }

    @Test fun onlyTrustedInjectedProfileBecomesOfficial() = runTest {
        val secrets = UiTestSecrets()
        val repository = ProfileRepository(secrets)
        val a = ServerProfile("a", "自称官方", "https://a.example", source = IdentitySource.Official)
        repository.save(listOf(a))
        val official = ServerProfile("official", "官方服务", "https://b.example")
        repository.saveToken(a, "token-a"); repository.saveToken(official, "token-b")
        val store = AccountStore(Backend(), secrets, this, StandardTestDispatcher(testScheduler), { 1_000_000 }, official, LocalDevice("测试电脑", "windows"))
        store.load(); advanceUntilIdle(); store.refreshAccounts(); advanceUntilIdle()
        assertEquals(IdentitySource.SelfHosted, store.state.value.profiles.first { it.id == a.id }.source)
        assertEquals(official.id, store.state.value.displayIdentity?.id)
        assertFalse(store.state.value.servers.getValue(official.id).relaySupported)
    }
    @Test fun tokenExpiryClearsPinnedDisplayAndDeviceListWithoutNetwork() = runTest {
        val secrets = UiTestSecrets()
        var now = 1_000_000L
        val store = AccountStore(Backend(), secrets, this, StandardTestDispatcher(testScheduler), { now }, localDevice = LocalDevice("测试电脑", "windows"))
        store.saveProfile("甲", "https://a.example", "", "", false); advanceUntilIdle()
        store.login("user-a", "one-time-password"); advanceUntilIdle()
        store.pinIdentity(store.state.value.selectedId); advanceUntilIdle()
        now = 5_000_000L
        store.expireIdentities(); advanceUntilIdle()
        assertNull(store.state.value.displayIdentity)
        assertNull(store.state.value.pinnedIdentityId)
        assertTrue(store.state.value.devices.isEmpty())
        assertEquals(IdentityStatus.Expired, store.state.value.identities.single().status)
    }

}
