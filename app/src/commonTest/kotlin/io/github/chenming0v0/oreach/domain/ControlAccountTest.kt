// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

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
class ControlAccountTest {
    @Test fun loginRegistersDeviceUsingIsolatedTokenAndReadsControlSnapshots() = runTest {
        val engine = ControlFixture()
        val secrets = UiTestSecrets()
        val store = AccountStore(engine, secrets, this, StandardTestDispatcher(testScheduler), { 1_000_000 },
            localDevice = LocalDevice("测试电脑", "windows"))
        store.saveProfile("家里", "https://home.example", "aa".repeat(32), "", true); advanceUntilIdle()
        store.login("alice", "one-time-password"); advanceUntilIdle()
        val profile = store.state.value.selected!!
        val register = engine.calls.single { it.first == "control_plane" && it.second.text("op") == "register" }.second
        assertEquals(setOf("op", "source", "token", "display_name", "platform"), register.keys)
        assertEquals(profile.id, (register["source"] as JsonObject).text("profile_id"))
        assertEquals(profile.fingerprint, (register["source"] as JsonObject).text("fingerprint"))
        assertEquals(CONTROL_TOKEN, register.text("token"))
        assertEquals("windows", register.text("platform"))
        assertEquals(CONTROL_LOCAL, store.state.value.controls.getValue(profile.id).deviceId)
        assertEquals(CONTROL_PEER, store.state.value.devices.single().id)
        assertEquals("one-time-password", secrets.values[profile.passwordKey])
        assertEquals(CONTROL_TOKEN, secrets.values[profile.tokenKey])
        assertTrue(engine.calls.any { it.second.text("op") == "sessions" })
    }

    @Test fun pageRestorationUsesExistingCoreRegistrationWithoutRotatingDevice() = runTest {
        val engine = ControlFixture()
        val secrets = UiTestSecrets()
        val repository = ProfileRepository(secrets)
        repository.save(listOf(CONTROL_PROFILE)); repository.saveToken(CONTROL_PROFILE, CONTROL_TOKEN)
        repository.saveExpiry(CONTROL_PROFILE, 5000)
        engine.registered[CONTROL_PROFILE.id] = parseObject(controlProfileJson())
        val store = AccountStore(engine, secrets, this, StandardTestDispatcher(testScheduler), { 1_000_000 })
        store.load(); advanceUntilIdle(); store.refreshAccounts(); advanceUntilIdle()
        assertTrue(store.state.value.controls.containsKey(CONTROL_PROFILE.id))
        assertFalse(engine.calls.any { it.second.text("op") == "register" })
    }

    @Test fun logoutCancelsOnlyItsProfileAndReportsPendingRevocation() = runTest {
        val engine = ControlFixture()
        val secrets = UiTestSecrets()
        val store = AccountStore(engine, secrets, this, StandardTestDispatcher(testScheduler), { 1_000_000 },
            localDevice = LocalDevice("测试电脑", "windows"))
        store.saveProfile("甲", "https://a.example", "", "", false); advanceUntilIdle()
        store.login("alice", "a-password"); advanceUntilIdle()
        val a = store.state.value.selected!!
        store.saveProfile("乙", "https://b.example", "", "", false); advanceUntilIdle()
        store.login("alice", "b-password"); advanceUntilIdle()
        val b = store.state.value.selected!!
        store.pinIdentity(b.id); advanceUntilIdle(); store.logout(); advanceUntilIdle()
        assertEquals(CONTROL_TOKEN, secrets.values[a.tokenKey]); assertNull(secrets.values[b.tokenKey])
        assertEquals("a-password", secrets.values[a.passwordKey]); assertNull(secrets.values[b.passwordKey])
        assertEquals(setOf(a.id), engine.registered.keys)
        assertEquals(a.id, store.state.value.displayIdentity?.id)
        assertNull(store.state.value.pinnedIdentityId)
        assertTrue(store.state.value.message!!.contains("处理中"))
        assertFalse(engine.calls.any { it.first == "backend" && it.second.text("path") == "/v0/auth/logout" })
    }

    @Test fun cancellationBeforeStorageReadStillLogsOutCoreProfile() = runTest {
        val secrets = UiTestSecrets()
        val engine = ControlFixture()
        val repository = ProfileRepository(secrets)
        repository.save(listOf(CONTROL_PROFILE)); repository.select(CONTROL_PROFILE.id); repository.saveToken(CONTROL_PROFILE, CONTROL_TOKEN)
        engine.registered[CONTROL_PROFILE.id] = parseObject(controlProfileJson())
        val job = Job()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = AccountStore(engine, secrets, CoroutineScope(dispatcher + job), dispatcher, { 1_000_000 })
        store.load(); advanceUntilIdle(); store.logout(); job.cancel(); advanceUntilIdle()
        assertTrue(engine.registered.isEmpty()); assertNull(repository.token(CONTROL_PROFILE))
        assertTrue(engine.calls.any { it.second.text("op") == "logout" })
    }

    @Test fun revokingLocalDeviceDoesNotAutoRegisterOnRefreshOrRestore() = runTest {
        val secrets = UiTestSecrets()
        val engine = ControlFixture()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = AccountStore(engine, secrets, this, dispatcher, { 1_000_000 }, localDevice = LocalDevice("电脑", "windows"))
        store.saveProfile("家里", "https://home.example", "", "", false); advanceUntilIdle()
        store.login("alice", "password"); advanceUntilIdle()
        val profile = store.state.value.selected!!
        store.revokeDevice(profile.id, CONTROL_LOCAL); advanceUntilIdle()
        store.refreshAccounts(); advanceUntilIdle()
        val restored = AccountStore(engine, secrets, this, dispatcher, { 1_000_000 }, localDevice = LocalDevice("电脑", "windows"))
        restored.load(); advanceUntilIdle(); restored.refreshAccounts(); advanceUntilIdle()
        assertTrue(restored.state.value.controls.isEmpty())
        assertEquals(1, engine.calls.count { it.second.text("op") == "register" })
        restored.verifyAccount(); advanceUntilIdle()
        assertEquals(2, engine.calls.count { it.second.text("op") == "register" })
    }

    @Test fun missingPlatformOrTrustedOfficialConfigurationCannotInventRegistration() = runTest {
        val engine = ControlFixture()
        val store = AccountStore(engine, UiTestSecrets(), this, StandardTestDispatcher(testScheduler), { 1_000_000 })
        store.saveProfile("家里", "https://home.example", "", "", false); advanceUntilIdle()
        store.login("alice", "password"); advanceUntilIdle()
        assertTrue(store.state.value.controls.isEmpty())
        assertEquals("device_configuration", store.state.value.servers.values.single().notice?.code)
        assertFalse(engine.calls.any { it.second.text("op") == "register" })
        val official = CONTROL_PROFILE.copy(source = IdentitySource.Official)
        val error = kotlin.test.assertFailsWith<InputFailure> { readControlProfile(official, parseObject(controlProfileJson())) }
        assertEquals("official_not_configured", error.code)
    }
}
