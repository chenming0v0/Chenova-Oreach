// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.ui.desktop.DesktopModel
import io.github.chenming0v0.oreach.ui.desktop.LoginTsModal
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.phone.PhoneModal
import io.github.chenming0v0.oreach.ui.phone.PhoneUiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class SessionRecoveryTest {
    private val official = ServerProfile("official", "官方", "https://official.example", source = IdentitySource.Official)
    private val refresh = "r1_" + "R".repeat(43)
    private val user = """{"account_id":"$CONTROL_ACCOUNT","username":"alice"}"""
    private fun session(access: String, expiry: Long, issueRefresh: Boolean) =
        """{"account":$user,"access_token":"$access","token_type":"Bearer","expires_at":$expiry${if (issueRefresh) ",\"refresh_token\":\"$refresh\"" else ""}}"""

    @Test fun selfHostedSessionSurvivesOfflineRestartAndRenewsOnce() = runTest {
        val server = ServerProfile("private", "自建", "https://private.example")
        val storage = UiTestSecrets()
        ProfileRepository(storage).save(listOf(server))
        val core = ControlFixture()
        var now = 1_000L
        var failure: String? = null
        var refreshes = 0
        val engine = object : EnginePort by core {
            override suspend fun request(operation: String, payload: String): String {
                if (operation != "backend") return core.request(operation, payload)
                val request = parseObject(payload)
                return when (val path = request.requiredText("path")) {
                    "/v0/auth/login" -> {
                        assertTrue(request.flag("persistent_session"))
                        session(CONTROL_TOKEN, 1_500, true)
                    }
                    "/v0/auth/refresh" -> {
                        assertEquals(refresh, (request["body"] as JsonObject).text("refresh_token"))
                        failure?.let { throw InputFailure(it) }
                        refreshes++
                        session("a1_" + "N".repeat(43), now + 86400, false)
                    }
                    "/v0/account" -> user
                    else -> error(path)
                }
            }
        }
        fun store() = AccountStore(engine, storage, this, StandardTestDispatcher(testScheduler), { now * 1000 }, null)
        val first = store()
        first.load(); advanceUntilIdle()
        first.login("alice", "password"); advanceUntilIdle()
        now = 2_000
        failure = "timeout"
        val reopened = store()
        reopened.load(); advanceUntilIdle()
        reopened.refreshAccounts(); advanceUntilIdle()
        assertEquals(IdentityStatus.Offline, reopened.state.value.selectedIdentity?.status)
        assertFalse(reopened.state.value.routeAllowed(server.id, now))
        failure = null
        reopened.refreshAccounts()
        reopened.refreshAccounts()
        advanceUntilIdle()
        assertEquals(1, refreshes)
        assertEquals(refresh, readSession(storage, server)?.refresh)
        assertTrue(reopened.state.value.routeAllowed(server.id, now))
        now += 86401
        failure = "unauthorized"
        reopened.refreshAccounts(); advanceUntilIdle()
        assertNull(storage.read(server.tokenKey))
        assertNull(reopened.state.value.selectedIdentity)
    }

    @Test fun offlineRestartKeepsDevicesAndPinUntilRefreshIsRejected() = runTest {
        val storage = UiTestSecrets()
        val control = ControlFixture().apply { registered[official.id] = parseObject(controlProfileJson(official)) }
        var now = 1_000L
        var failure: String? = null
        val calls = mutableListOf<String>()
        val engine = object : EnginePort by control {
            override suspend fun request(operation: String, payload: String): String {
                if (operation != "backend") return control.request(operation, payload)
                val request = parseObject(payload)
                val path = request.requiredText("path"); calls += path
                failure?.let { throw InputFailure(it) }
                return when (path) {
                    "/v0/auth/login" -> { assertTrue(request.flag("persistent_session")); session(CONTROL_TOKEN, 1_500, true) }
                    "/v0/auth/refresh" -> {
                        assertEquals(refresh, (request["body"] as JsonObject).text("refresh_token"))
                        session("a1_" + "N".repeat(43), now + 86400, false)
                    }
                    "/v0/account" -> user
                    else -> error(path)
                }
            }
        }
        fun store() = AccountStore(engine, storage, this, StandardTestDispatcher(testScheduler), { now * 1000 }, official)
        val first = store()
        first.load(); advanceUntilIdle(); first.login("alice", "password"); advanceUntilIdle()
        first.pinIdentity(official.id); advanceUntilIdle()
        assertEquals(CONTROL_PEER, first.state.value.devices.single().id)
        failure = "timeout"; first.refreshAccounts(); advanceUntilIdle()
        assertEquals("暂时离线", first.state.value.officialStatus)
        assertEquals(official.id, first.state.value.pinnedIdentityId)
        assertFalse(first.state.value.routeAllowed(official.id, now))
        assertNotNull(first.state.value.controls[official.id])

        now = 2_000; calls.clear()
        val reopened = store(); reopened.load(); advanceUntilIdle()
        reopened.refreshAccounts(); advanceUntilIdle(); reopened.expireIdentities(); advanceUntilIdle()
        assertEquals(listOf("/v0/auth/refresh"), calls)
        assertEquals("alice", reopened.state.value.displayIdentity?.username)
        assertFalse(reopened.state.value.devices.single().online)
        assertEquals(official.id, reopened.state.value.pinnedIdentityId)
        assertTrue(reopened.state.value.officialStored)
        failure = null; reopened.refreshAccounts(); advanceUntilIdle()
        assertTrue(reopened.state.value.routeAllowed(official.id, now))
        assertEquals(1_000_000, reopened.state.value.officialIdentity?.lastLoginAt)
        assertTrue(reopened.state.value.devices.single().online)
        assertEquals("password", storage.read(official.passwordKey))
        assertFalse(reopened.state.value.toString().contains(refresh))

        calls.clear(); failure = "unauthorized"; reopened.refreshAccounts(); advanceUntilIdle()
        assertEquals(listOf("/v0/account", "/v0/auth/refresh"), calls)
        assertFalse(reopened.state.value.officialStored); assertNull(reopened.state.value.pinnedIdentityId)
        assertTrue(reopened.state.value.devices.isEmpty()); assertNull(storage.read(official.tokenKey))
        assertNull(storage.read(official.deviceCacheKey))
    }

    @Test fun explicitLogoutRevokesRenewableSessionEvenWhenNoDeviceIsRegistered() = runTest {
        for (registered in listOf(false, true)) {
            val storage = UiTestSecrets()
            val core = ControlFixture()
            val calls = mutableListOf<String>()
            val engine = object : EnginePort by core {
                override suspend fun request(operation: String, payload: String): String {
                    val input = parseObject(payload)
                    if (operation == "control_plane" && input.text("op") == "logout") {
                        calls += "retire"
                        assertEquals(refresh, input.text("refresh_token"))
                        return if (registered) """{"logged_out":true,"remote_revocation":"complete"}""" else """{"logged_out":true}"""
                    }
                    if (operation != "backend") return core.request(operation, payload)
                    assertEquals("/v0/auth/revoke", input.text("path"))
                    assertEquals(refresh, (input["body"] as JsonObject).text("refresh_token"))
                    calls += "revoke"
                    return ""
                }
            }
            val saved = AccountSession(CONTROL_TOKEN, refresh, 5_000, 1_000, CONTROL_ACCOUNT, "alice")
            storage.write(official.tokenKey, saved.encode(official))
            val store = AccountStore(engine, storage, this, StandardTestDispatcher(testScheduler), { 1_000_000 }, official)
            store.load(); advanceUntilIdle(); store.logout(); advanceUntilIdle()
            assertEquals(if (registered) listOf("retire") else listOf("retire", "revoke"), calls)
            assertFalse(store.state.value.officialStored); assertNull(storage.read(official.tokenKey))
            assertNull(store.state.value.notice)
        }
    }

    @Test fun coldStartRetriesAndPlatformWakeRestoresExistingNodeWithoutInteractiveLogin() = runTest {
        val core = TailnetTestEngine()
        val wake = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val calls = mutableListOf<String>()
        var failure: String? = "network_not_initialized"
        var response = tunnelSnapshot()
        val engine = object : EnginePort by core {
            override val tailscaleConfigured = true
            override val connectivityRestored = wake
            override suspend fun request(operation: String, payload: String): String {
                if (operation != "tailscale") return core.request(operation, payload)
                calls += parseObject(payload).requiredText("op")
                failure?.let { throw InputFailure(it) }
                return response
            }
        }
        val runtime = UiRuntime(engine, UiTestSecrets(), this, mediaPlatform = MediaTestPort())
        try {
            runtime.start(); runCurrent()
            assertEquals(listOf("initialize"), calls)
            failure = null; advanceTimeBy(5_001); runCurrent()
            assertEquals(listOf("initialize", "initialize"), calls)
            assertTrue(runtime.state.value.tailscale.ready)
            failure = "timeout"; wake.emit(Unit); runCurrent()
            var state = runtime.state.value.tailscale
            assertEquals("actual-user", state.identity?.username); assertEquals(1, state.peers.size)
            assertTrue(state.reconnecting); assertFalse(state.ready)
            failure = null; response = tunnelSnapshot(false).replace("NeedsLogin", "Starting")
            wake.emit(Unit); runCurrent(); assertTrue(runtime.state.value.tailscale.reconnecting)
            response = tunnelSnapshot(); wake.emit(Unit); runCurrent()
            state = runtime.state.value.tailscale
            assertTrue(state.ready); assertFalse(state.reconnecting)
            response = tunnelSnapshot(false); wake.emit(Unit); runCurrent()
            assertNull(runtime.state.value.tailscale.identity)
            assertTrue(runtime.state.value.tailscale.peers.isEmpty())
            assertTrue(calls.all { it in setOf("initialize", "snapshot") })
        } finally { runtime.dispose() }
    }

    @Test fun selectedTailnetRouteRecoversOnlyWhileStillValid() = runTest {
        var now = 1_000_000L
        val state = ConnectionStore(TailnetTestEngine(), this, nowMillis = { now })
        val node = tsTunnel()
        state.updateRoutes(AccountState(), node)
        state.discoverRoutes(TS_PEER, purpose = SessionPurpose.RemoteControl); runCurrent()
        state.selectRoute(TS_ROUTE)
        fun selected() = state.state.value.routes.effective(TS_PEER, now)?.id
        assertEquals(TS_ROUTE, selected())
        state.updateRoutes(AccountState(), node.copy(reconnecting = true)); assertNull(selected())
        state.updateRoutes(AccountState(), node); assertEquals(TS_ROUTE, selected())
        state.updateRoutes(AccountState(), node.copy(reconnecting = true)); now += 60_000
        state.updateRoutes(AccountState(), node); assertNull(selected())
    }

    @Test fun dismissingBrowserWaitDoesNotDispatchLogoutOnEitherPlatform() = runTest {
        val calls = mutableListOf<UiAction>()
        val actions = object : UiActions {
            override val state = MutableStateFlow(UiSnapshot())
            override suspend fun dispatch(action: UiAction): UiResult { calls += action; return UiResult.Completed("") }
        }
        val phone = PhoneUiState(this, actions)
        val modal = PhoneModal.LoginTs().apply { waiting = true; pending = true }
        phone.push(modal); phone.pop(); assertTrue(modal.closing)
        val desktop = DesktopModel(this, actions)
        val dialog = LoginTsModal(waiting = true)
        desktop.openModal(dialog); desktop.closeModal(); assertFalse(dialog.visible)
        runCurrent(); assertTrue(calls.isEmpty())
    }
}
