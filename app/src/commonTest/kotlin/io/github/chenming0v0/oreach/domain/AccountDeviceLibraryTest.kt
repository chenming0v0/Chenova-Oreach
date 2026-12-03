// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.SecretStore
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountDeviceLibraryTest {
    private class MemorySecrets : SecretStore {
        val values = mutableMapOf<String, String>()
        var failRead = false
        var failLibraryWrite = false
        override fun read(key: String): String? {
            if (failRead && key == "device-library") error("io")
            return values[key]
        }
        override fun write(key: String, value: String) {
            if (failLibraryWrite && key == "device-library") error("io")
            values[key] = value
        }
        override fun delete(key: String) { values.remove(key) }
    }

    private class Backend : EnginePort {
        var registrationMode = "open"
        var registrationFailure: String? = null
        val registrationRequests = mutableListOf<JsonObject>()
        val renameRequests = mutableListOf<JsonObject>()
        private val renamed = mutableMapOf<String, String>()
        override suspend fun request(operation: String, payload: String): String {
            val request = parseObject(payload)
            if (operation == "control_plane") return control(request)
            if (operation != "backend") return "{}"
            val path = request.requiredText("path")
            val url = request.requiredText("url")
            return when (request.requiredText("method") to path) {
                "GET" to "/v0/capabilities" -> """{"registration_mode":"$registrationMode","features":{"accounts":true}}"""
                "POST" to "/v0/auth/register" -> {
                    registrationRequests += request
                    registrationFailure?.let { """{"error":{"code":"$it"}}""" }
                        ?: """{"account_id":"new-account","username":"${(request["body"] as JsonObject).requiredText("username")}","created_at":1000}"""
                }
                "POST" to "/v0/auth/login" -> {
                    val body = request["body"] as JsonObject
                    val account = if (url.endsWith("a.example")) "account-a" else "account-b"
                    """{"access_token":"token-${account}","token_type":"Bearer","expires_at":4102444800,"account":{"account_id":"$account","username":"${body.requiredText("username")}"}}"""
                }
                "PATCH" to "/v0/devices/shared-device" -> {
                    renameRequests += request
                    val name = (request["body"] as JsonObject).requiredText("display_name")
                    renamed[url] = name
                    val accountName = if (url.endsWith("a.example")) "Remote A" else "Remote B"
                    val display = renamed[url] ?: accountName
                    """{"device_id":"shared-device","display_name":"$display","platform":"windows","online":true,"accepting_sessions":false,"lease_expires_at":4102444800}"""
                }
                else -> "{}"
            }
        }

        private fun control(request: JsonObject): String {
            val profileId = request.requiredText("profile_id")
            val suffix = if (profileId == "1") "a" else "b"
            val origin = "https://$suffix.example"
            return when (request.requiredText("op")) {
                "status" -> """{"profile_id":"$profileId","source":"self_hosted","origin":"$origin","server_instance_id":"instance-$suffix","account":{"account_id":"account-$suffix"},"device":{"device_id":"local-$suffix"},"registered":true,"expires_at":4102444800,"listening_until":0,"polling_until":0,"sessions":[]}"""
                "list" -> {
                    val displayName = renamed[origin] ?: "Remote ${suffix.uppercase()}"
                    """{"items":[{"device_id":"shared-device","display_name":"$displayName","platform":"windows","online":true,"accepting_sessions":false,"lease_expires_at":4102444800}]}"""
                }
                "sessions" -> """{"items":[]}"""
                else -> "{}"
            }
        }
        override fun shutdown() = Unit
    }

    @Test
    fun registrationUsesLivePolicyAndDoesNotCreateLoginOrStoreSecrets() = runTest {
        val secrets = MemorySecrets()
        val backend = Backend()
        val store = AccountStore(backend, secrets, this, StandardTestDispatcher(testScheduler), nowMillis = { 1_000_000_000L })
        store.saveProfile("甲", "https://a.example", "", "", false); advanceUntilIdle()
        val profile = store.state.value.selected!!

        store.refreshRegistrationMode(profile.id); advanceUntilIdle()
        assertEquals(RegistrationMode.Open, store.state.value.registrationModes[profile.id])
        store.registerAccount(profile.id, "alice", "Abcdefghi!", "ignored-in-open-mode"); advanceUntilIdle()
        assertNull(backend.registrationRequests.single()["body"].let { it as JsonObject }.text("invite_code"))
        assertTrue(store.state.value.identities.isEmpty())
        assertTrue(store.state.value.controls.isEmpty())
        assertNull(secrets.values[profile.tokenKey])
        assertNull(secrets.values[profile.passwordKey])
        assertEquals("账号已创建，请使用登录表单登录。", store.state.value.message)

        backend.registrationMode = "invite"
        backend.registrationFailure = "USERNAME_TAKEN"
        store.registerAccount(profile.id, "alice", "Abcdefghi!", "invite-code-123456"); advanceUntilIdle()
        assertEquals(RegistrationMode.Invite, store.state.value.registrationModes[profile.id])
        assertEquals("username_taken", store.state.value.notice?.code)
        assertNull(secrets.values[profile.tokenKey])
        backend.registrationFailure = null
        store.registerAccount(profile.id, "alice", "Abcdefghi!", "invite-code-123456"); advanceUntilIdle()
        assertEquals("invite-code-123456", (backend.registrationRequests.last()["body"] as JsonObject).text("invite_code"))
        assertTrue(store.state.value.identities.isEmpty())

        backend.registrationMode = "closed"
        val sent = backend.registrationRequests.size
        store.registerAccount(profile.id, "alice", "Abcdefghi!", ""); advanceUntilIdle()
        assertEquals(RegistrationMode.Closed, store.state.value.registrationModes[profile.id])
        assertEquals("registration_closed", store.state.value.notice?.code)
        assertEquals(sent, backend.registrationRequests.size)
    }

    @Test
    fun invalidRegistrationNeverReachesBackendAndOldPasswordsStillLogin() = runTest {
        val secrets = MemorySecrets()
        val backend = Backend()
        val store = AccountStore(backend, secrets, this, StandardTestDispatcher(testScheduler), nowMillis = { 1_000_000_000L })
        store.saveProfile("甲", "https://a.example", "", "", false); advanceUntilIdle()
        val profile = store.state.value.selected!!
        for ((username, password, code) in listOf(
            Triple("辰林", "Abcdefghi!", "registration_username"),
            Triple("alice", "Abcdefgh!", "registration_password_length"),
            Triple("alice", "abcdefghi!", "registration_password_uppercase"),
            Triple("alice", "ABCDEFGHI!", "registration_password_lowercase"),
            Triple("alice", "Abcdefghij", "registration_password_symbol"),
        )) {
            store.registerAccount(profile.id, username, password, ""); advanceUntilIdle()
            assertEquals(code, store.state.value.notice?.code)
        }
        assertTrue(backend.registrationRequests.isEmpty())
        store.login("alice", "legacy-password-12"); advanceUntilIdle()
        assertNull(store.state.value.notice)
        assertEquals("legacy-password-12", secrets.values[profile.passwordKey])
        assertEquals("alice", store.state.value.identities.single().username)
    }

    @Test
    fun deviceRenameUsesTheMatchingProfileTokenAndUpdatesOnlyThatProfile() = runTest {
        val secrets = MemorySecrets()
        val backend = Backend()
        val store = AccountStore(backend, secrets, this, StandardTestDispatcher(testScheduler), nowMillis = { 1_000_000_000L })
        store.saveProfile("甲", "https://a.example", "", "", false); advanceUntilIdle()
        val profileA = store.state.value.selected!!
        store.login("alice", "private-password-12"); advanceUntilIdle()
        store.saveProfile("乙", "https://b.example", "", "", false); advanceUntilIdle()
        val profileB = store.state.value.selected!!
        store.login("bob", "private-password-12"); advanceUntilIdle()

        store.select(profileA); advanceUntilIdle()
        store.renameDevice(profileA.id, "shared-device", "工作电脑", userConfirmed = true); advanceUntilIdle()
        assertEquals("工作电脑", store.state.value.servers.getValue(profileA.id).devices.single().name)
        assertEquals("Remote B", store.state.value.servers.getValue(profileB.id).devices.single().name)
        assertEquals("token-account-a", backend.renameRequests.single().text("token"))
        assertEquals("PATCH", backend.renameRequests.single().text("method"))
        val unicodeName = "😀".repeat(24) + "a".repeat(32)
        store.renameDevice(profileA.id, "shared-device", unicodeName, userConfirmed = true); advanceUntilIdle()
        assertEquals(unicodeName, store.state.value.servers.getValue(profileA.id).devices.single().name)
        assertEquals(2, backend.renameRequests.size)

        store.select(profileB); advanceUntilIdle()
        store.renameDevice(profileB.id, "shared-device", "未确认名称", userConfirmed = false); advanceUntilIdle()
        assertEquals("permission_denied", store.state.value.notice?.code)
        assertEquals(2, backend.renameRequests.size)
        store.renameDevice(profileB.id, "missing-device", "不应更新", userConfirmed = true); advanceUntilIdle()
        assertEquals("not_found", store.state.value.notice?.code)
        assertEquals(2, backend.renameRequests.size)
    }

    @Test
    fun libraryRenameAndRecentRemovalKeepProfileAndFavoriteIdentity() = runTest {
        val secrets = MemorySecrets()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val library = DeviceLibrary(secrets, this, dispatcher)
        library.load(); advanceUntilIdle()
        val a = SavedDevice("shared", "设备甲", "profile-a")
        val b = SavedDevice("shared", "设备乙", "profile-b")
        library.toggleFavorite(a); advanceUntilIdle()
        library.connected(a, 100); advanceUntilIdle()
        library.toggleFavorite(b); advanceUntilIdle()
        library.connected(b, 110); advanceUntilIdle()
        library.connected(SavedDevice("temporary", "临时设备", "profile-b"), 120); advanceUntilIdle()

        library.rename("profile-a", "shared", "新服务端名称"); advanceUntilIdle()
        assertEquals("新服务端名称", library.state.value.devices.first { it.trustKey == a.trustKey }.name)
        assertEquals("设备乙", library.state.value.devices.first { it.trustKey == b.trustKey }.name)

        library.removeRecent(a); advanceUntilIdle()
        assertTrue(library.state.value.devices.first { it.trustKey == a.trustKey }.favorite)
        assertNull(library.state.value.devices.first { it.trustKey == a.trustKey }.lastConnectedAt)
        library.removeRecent(SavedDevice("temporary", "临时设备", "profile-b")); advanceUntilIdle()
        assertFalse(library.state.value.devices.any { it.id == "temporary" })
        library.connected(a, 130); advanceUntilIdle()
        assertEquals(130L, library.state.value.devices.first { it.trustKey == a.trustKey }.lastConnectedAt)
        library.clearRecent(); advanceUntilIdle()
        assertEquals(setOf(a.trustKey, b.trustKey), library.state.value.devices.map { it.trustKey }.toSet())
        assertTrue(library.state.value.devices.all { it.favorite && it.lastConnectedAt == null })

        val restored = DeviceLibrary(secrets, this, dispatcher)
        restored.load(); advanceUntilIdle()
        assertEquals(library.state.value.devices, restored.state.value.devices)
    }

    @Test
    fun storageReadOrWriteFailureNeverReplacesExistingLibraryData() = runTest {
        val secrets = MemorySecrets()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val library = DeviceLibrary(secrets, this, dispatcher)
        library.connected(SavedDevice("peer", "现有设备", "profile-a"), 100); advanceUntilIdle()
        val original = library.state.value.devices

        secrets.failLibraryWrite = true
        library.clearRecent(); advanceUntilIdle()
        assertEquals(original, library.state.value.devices)
        assertEquals("io", library.state.value.notice?.code)

        secrets.failLibraryWrite = false
        secrets.failRead = true
        library.load(); advanceUntilIdle()
        assertEquals(original, library.state.value.devices)
        assertEquals("io", library.state.value.notice?.code)
    }
}
