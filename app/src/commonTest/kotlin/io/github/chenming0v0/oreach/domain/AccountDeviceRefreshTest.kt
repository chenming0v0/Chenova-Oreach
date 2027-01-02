// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlin.test.*

class AccountDeviceRefreshTest {
    private fun TestScope.restored(engine: ControlFixture, clock: () -> Long): AccountStore {
        val storage = UiTestSecrets()
        ProfileRepository(storage).apply {
            save(listOf(CONTROL_PROFILE))
            saveToken(CONTROL_PROFILE, CONTROL_TOKEN)
            saveExpiry(CONTROL_PROFILE, 5000)
        }
        engine.registered[CONTROL_PROFILE.id] = parseObject(controlProfileJson())
        val store = AccountStore(engine, storage, this, StandardTestDispatcher(testScheduler), clock)
        store.load(); runCurrent()
        store.refreshAccounts(); runCurrent()
        assertEquals(CONTROL_PEER, store.state.value.devices.single().id)
        engine.calls.clear()
        return store
    }

    @Test fun backgroundListIsThrottledAndBacksOffAfterRateLimit() = runTest {
        val engine = ControlFixture()
        var now = 1_000_000L
        val store = restored(engine) { now }
        now += 19_999
        store.refreshDeviceStatusIfDue(); runCurrent()
        assertTrue(engine.calls.isEmpty())
        now++
        engine.controlOverride = { if (it.text("op") == "list") """{"items":[]}""" else null }
        store.refreshDeviceStatusIfDue(); store.refreshDeviceStatusIfDue(); runCurrent()
        assertTrue(store.state.value.devices.isEmpty())
        assertEquals(listOf("list"), engine.calls.map { it.second.text("op") })
        engine.controlOverride = { throw InputFailure("rate_limited") }
        now += 20_000
        store.refreshDeviceStatusIfDue(); runCurrent()
        now += 20_000
        store.refreshDeviceStatusIfDue(); runCurrent()
        assertEquals(2, engine.calls.size)
        assertEquals("rate_limited", store.state.value.servers[CONTROL_PROFILE.id]?.notice?.code)
    }

    @Test fun discardedRateLimitStillDelaysFurtherBackgroundQueries() = runTest {
        val engine = ControlFixture()
        var now = 1_000_000L
        val store = restored(engine) { now }
        engine.controlOverride = {
            store.select(CONTROL_PROFILE) // 响应返回时另一个操作已持有账号状态。
            throw InputFailure("rate_limited")
        }
        now += 20_000
        store.refreshDeviceStatusIfDue(); runCurrent()
        assertNull(store.state.value.servers[CONTROL_PROFILE.id]?.notice)
        engine.controlOverride = null
        now += 59_999
        store.refreshDeviceStatusIfDue(); runCurrent()
        assertEquals(1, engine.calls.size)
        now++
        store.refreshDeviceStatusIfDue(); runCurrent()
        assertEquals(2, engine.calls.size)
    }

    @Test fun backgroundListNeverRestoresDevicesAfterLogout() = runTest {
        val engine = ControlFixture()
        var now = 1_000_000L
        val store = restored(engine) { now }
        val release = CompletableDeferred<Unit>()
        engine.controlOverride = { request ->
            if (request.text("op") == "list") release.await()
            null
        }
        now += 20_000
        store.refreshDeviceStatusIfDue(); runCurrent()
        assertEquals("list", engine.calls.single().second.text("op"))
        assertFalse(store.state.value.busy)
        store.logout(); runCurrent()
        release.complete(Unit); runCurrent()
        assertTrue(store.state.value.servers.isEmpty())
        assertTrue(store.state.value.controls.isEmpty())
        assertFalse(store.state.value.hasStoredToken)
    }

    @Test fun switchingSelfHostedAccountDiscardsOldDevicesEvenIfRegistrationFails() = runTest {
        val core = ControlFixture()
        var switch = false
        val engine = object : EnginePort by core {
            override suspend fun request(operation: String, payload: String): String {
                val reply = core.request(operation, payload)
                return if (operation == "backend" && switch) reply.replace(CONTROL_ACCOUNT, "second-account") else reply
            }
        }
        val store = AccountStore(engine, UiTestSecrets(), this, StandardTestDispatcher(testScheduler), { 1_000_000L },
            localDevice = LocalDevice("测试电脑", "windows"))
        store.saveProfile("家里", CONTROL_PROFILE.url, "", "", false); runCurrent()
        store.login("alice", "test"); runCurrent()
        assertEquals(CONTROL_PEER, store.state.value.devices.single().id)
        switch = true
        core.controlOverride = { if (it.text("op") == "register") throw InputFailure("unavailable") else null }
        store.login("bob", "test"); runCurrent()
        assertEquals("second-account", store.state.value.accountId)
        assertTrue(store.state.value.devices.isEmpty())
        assertTrue(store.state.value.controls.isEmpty())
    }

    @Test fun registrationChangeBetweenListAndControlStatusRejectsTheResponse() = runTest {
        val engine = ControlFixture()
        val store = restored(engine) { 1_000_000L }
        engine.controlOverride = {
            if (it.text("op") == "list") {
                engine.registered[CONTROL_PROFILE.id] = parseObject(controlProfileJson(account = "other"))
                """{"items":[]}"""
            } else null
        }
        store.refreshAccounts(); runCurrent()
        assertEquals(CONTROL_PEER, store.state.value.devices.single().id)
        val control = store.state.value.controls.getValue(CONTROL_PROFILE.id)
        assertEquals(CONTROL_ACCOUNT, control.accountId)
        assertFalse(control.usableAt(1000))
        assertEquals("identity_changed", control.notice?.code)
    }

    @Test fun selectedRemoteCannotBeReplacedByAnotherTargetOrAnOldOwner() = runTest {
        val engine = ControlFixture()
        val discovery = RouteDiscovery(engine)
        val account = controlAccount()
        val registration = account.controls.values.single()
        val selected = SavedDevice(CONTROL_PEER, "同名设备", CONTROL_PROFILE.id,
            ownerAccount = registration.accountId, ownerInstance = registration.instanceId)
        suspend fun rejected(target: String, record: SavedDevice?, reason: String) {
            val failure = assertFailsWith<InputFailure> {
                discovery.discover(target, account, tsTunnel(), null, "udp", "", SessionPurpose.RemoteControl, record)
            }
            assertEquals(reason, failure.code)
        }
        rejected(TS_PEER, selected, "source_mismatch")
        rejected(CONTROL_PEER, selected.copy(ownerAccount = "other"), "source_mismatch")
        rejected(CONTROL_PEER, selected.copy(ownerInstance = "other"), "source_mismatch")
        rejected(CONTROL_PEER, selected.copy(assistId = "123456789"), "source_mismatch")
        rejected(CONTROL_LOCAL, selected.copy(id = CONTROL_LOCAL), "self_target")
        rejected(CONTROL_LOCAL, null, "self_target")
        val self = assertNotNull(tsTunnel().selfId)
        rejected(self, SavedDevice(self, "旧名称", TAILSCALE_IDENTITY), "self_target")
        assertTrue(engine.calls.isEmpty())
    }

    @Test fun selectedDeviceScopesRemoteQueriesButKeepsDiagnosticSources() = runTest {
        val requests = mutableListOf<JsonObject>()
        val engine = object : EnginePort by ControlFixture() {
            override suspend fun request(operation: String, payload: String): String {
                val request = parseObject(payload)
                requests += request
                return """{"target_device_id":"${request.requiredText("target_device_id")}","generated_at":1000000,"routes":[]}"""
            }
        }
        val discovery = RouteDiscovery(engine)
        val home = controlAccount()
        val extra = ServerProfile("other", "其他", "https://other.example")
        val account = home.copy(profiles = home.profiles + extra, controls = home.controls +
            (extra.id to home.controls.values.single().copy(profileId = extra.id, origin = extra.url)),
            identities = home.identities + home.identities.single().copy(id = extra.id))
        val tunnel = TailscaleState(loggedIn = true)
        val selected = SavedDevice(CONTROL_PEER, "目标", CONTROL_PROFILE.id)
        discovery.discover(selected.id, account, tunnel, null, "udp", "", SessionPurpose.RemoteControl, selected)
        discovery.discover(selected.id, account, tunnel, null, "udp", "", SessionPurpose.RemoteControl, selected.copy(profileId = TAILSCALE_IDENTITY))
        discovery.discover(selected.id, account, tunnel, null, "udp", "", SessionPurpose.Diagnostic, selected)
        assertEquals(listOf(listOf(CONTROL_PROFILE.id), emptyList(), listOf(CONTROL_PROFILE.id, extra.id)), requests.map { request ->
            (request["sources"] as JsonArray).map { (it as JsonObject).requiredText("profile_id") }
        })
        assertEquals(listOf(false, true, true), requests.map { it.flag("include_tailscale") })
    }
}
