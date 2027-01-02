// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.ui.session

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.*

class DeviceQuickConnectTest {
    private class DeviceEngine : EnginePort {
        val delegate = PreconnectRetryEngine()
        val control = ControlFixture()
        var ornovaDeviceId: String? = null
        val requests = mutableListOf<Pair<String, JsonObject>>()
        var infoReady = CompletableDeferred(Unit)
        var stopped = CompletableDeferred(Unit)
        var routesReady = CompletableDeferred(Unit)
        var signedIn = true
        var online = true
        var sameAccount = true
        var snapshotFailure: String? = null
        val routeErrors = mutableListOf<String>()

        override suspend fun request(operation: String, payload: String): String {
            val fields = parseObject(payload)
            requests += operation to fields
            when (operation) {
                "control_plane", "backend" -> return control.request(operation, payload)
                "info" -> infoReady.await()
                "disconnect" -> stopped.await()
                "tailscale" -> {
                    if (fields.text("op") == "logout") signedIn = false
                    if (fields.text("op") in setOf("snapshot", "refresh")) snapshotFailure?.let { throw InputFailure(it) }
                    val binding = ornovaDeviceId?.let { ",\"ornova_device_id\":\"$it\"" }.orEmpty()
                    return tunnelSnapshot(signedIn)
                        .replace("\"online\":true", "\"online\":$online")
                        .replace("\"same_account\":true", "\"same_account\":$sameAccount$binding")
                }
                "routes" -> {
                    routesReady.await()
                    if (routeErrors.isNotEmpty()) {
                        val reason = routeErrors.removeAt(0)
                        return """{"target_device_id":"node-peer","generated_at":1000000,"routes":[{"source":"tailscale","available":false,"reason_code":"$reason"}]}"""
                    }
                }
            }
            return delegate.request(operation, payload)
        }
        fun count(operation: String) = requests.count { it.first == operation }
        override fun shutdown() = Unit
    }

    private val connect = UiAction.ConnectDevice(SavedDevice(TS_PEER, "测试主机", TAILSCALE_IDENTITY), UiSessionMode.Control)

    private suspend fun TestScope.withRuntime(block: suspend (UiRuntime, DeviceEngine) -> Unit) {
        val engine = DeviceEngine()
        val ui = UiRuntime(engine, UiTestSecrets(), this, mediaPlatform = MediaTestPort(), clock = { 1_000_000L })
        try {
            assertIs<UiResult.Completed>(ui.dispatch(UiAction.InitializeTailscale))
            block(ui, engine)
        } finally { ui.dispose() }
    }

    @Test fun firstTapWaitsForTheEngineAndOnlyDialsOnceForTwoTaps() = runTest {
        withRuntime { ui, engine ->
            engine.infoReady = CompletableDeferred()
            ui.connections.reload()
            val first = async { ui.dispatch(connect) }
            val duplicate = async { ui.dispatch(connect) }
            runCurrent()
            assertFalse(first.isCompleted)
            assertEquals(0, engine.count("routes"))
            engine.infoReady.complete(Unit)
            assertIs<UiResult.Accepted>(first.await())
            assertIs<UiResult.Unavailable>(duplicate.await())
            runCurrent()
            assertEquals(1, engine.count("routes"))
            val request = engine.requests.single { it.first == "connect" }.second
            assertEquals(SessionPurpose.RemoteControl.wire, request.text("requested_grant"))
            assertTrue(request.flag("user_confirmed"))
        }
    }

    @Test fun verifiedPeerSurvivesSnapshotTimeoutAndFirstTapRefreshesTransientRoute() = runTest {
        withRuntime { ui, engine ->
            ui.connections.reload(); runCurrent()
            engine.snapshotFailure = "timeout"
            ui.tunnels.refresh(); runCurrent()
            assertTrue(ui.tunnels.state.value.loggedIn)
            assertFalse(ui.tunnels.state.value.ready)
            assertEquals(TS_PEER, ui.tunnels.state.value.peers.single().id)
            engine.snapshotFailure = null
            engine.routeErrors += "route_unavailable"
            assertIs<UiResult.Accepted>(ui.dispatch(connect))
            runCurrent()
            assertEquals(2, engine.count("routes"))
            assertEquals(1, engine.count("connect"))
            assertTrue(engine.requests.filter { it.first == "routes" }.all { it.second.flag("include_tailscale") })
        }
    }

    @Test fun tapDuringOldDisconnectWaitsForRelease() = runTest {
        withRuntime { ui, engine ->
            ui.connections.reload(); runCurrent()
            engine.stopped = CompletableDeferred()
            ui.dispatch(UiAction.Stop)
            val attempt = async { ui.dispatch(connect) }
            runCurrent(); assertFalse(attempt.isCompleted)
            engine.stopped.complete(Unit)
            assertIs<UiResult.Accepted>(attempt.await()); runCurrent()
            assertEquals(1, engine.count("connect"))
        }
    }

    @Test fun stopDuringRouteDiscoveryCancelsThePendingDial() = runTest {
        withRuntime { ui, engine ->
            ui.connections.reload(); runCurrent()
            engine.routesReady = CompletableDeferred()
            val attempt = async { ui.dispatch(connect) }
            runCurrent(); assertEquals(1, engine.count("routes"))
            ui.dispatch(UiAction.Stop); runCurrent()
            engine.routesReady.complete(Unit)
            assertIs<UiResult.Unavailable>(attempt.await()); runCurrent()
            assertEquals(0, engine.count("connect"))
        }
    }

    @Test fun denialAndExplicitLogoutKeepTheirReasonAndNeverDial() = runTest {
        withRuntime { ui, engine ->
            ui.connections.reload(); runCurrent()
            engine.routeErrors += "authorization_denied"
            assertEquals("authorization_denied", assertIs<UiResult.Unavailable>(ui.dispatch(connect)).code)
            assertIs<UiResult.Completed>(ui.dispatch(UiAction.LogoutTailscale))
            assertEquals("unauthorized", assertIs<UiResult.Unavailable>(ui.dispatch(connect)).code)
            assertFalse(ui.tunnels.state.value.loggedIn)
            assertEquals(1, engine.count("routes"))
            assertEquals(0, engine.count("connect"))
        }
    }

    @Test fun selfTargetIsRejectedFromTheEngineEvenBeforeUiPublication() = runTest {
        withRuntime { ui, engine ->
            ui.connections.reload(); runCurrent()
            val local = SavedDevice(assertNotNull(ui.connections.state.value.info).deviceId, "任意名称", "home")
            val result = assertIs<UiResult.Unavailable>(ui.dispatch(connect.copy(device = local)))
            assertEquals("self_target", result.code)
            assertNull(ui.state.value.pendingConnection)
            assertEquals(0, engine.count("routes"))
            assertEquals(0, engine.count("connect"))
        }
    }

    @Test fun tailnetSelfAndVerifiedLocalAliasesCannotOpenOrRestartAnyMode() = runTest {
        withRuntime { ui, engine ->
            ui.connections.reload(); runCurrent()
            engine.ornovaDeviceId = CONTROL_LOCAL
            ui.tunnels.refresh(); runCurrent()
            val self = assertNotNull(ui.tunnels.state.value.selfId)
            assertEquals(CONTROL_LOCAL, ui.tunnels.state.value.peers.single().ornovaDeviceId)
            for (id in listOf(self, TS_PEER)) {
                val alias = SavedDevice(id, "旧别名", TAILSCALE_IDENTITY, favorite = true, lastConnectedAt = 999_000L)
                for (mode in UiSessionMode.entries) {
                    for (action in listOf(UiAction.ConnectDevice(alias, mode), UiAction.Connect(alias, "old", mode, true),
                        UiAction.PrepareReconnect(alias, mode), UiAction.Discover(alias))) {
                        assertEquals("self_target", assertIs<UiResult.Unavailable>(ui.dispatch(action)).code)
                        assertNull(ui.state.value.pendingConnection)
                    }
                }
            }
            assertEquals(0, engine.count("disconnect"))
            assertEquals(0, engine.count("routes"))
            assertEquals(0, engine.count("connect"))
        }
    }

    @Test fun verifiedRemoteKeepsItsOriginalTargetWhenThePreferredSourceChangesDuringDiscovery() = runTest {
        val official = CONTROL_PROFILE.copy(id = "official", source = IdentitySource.Official)
        val session = AccountSession(CONTROL_TOKEN, null, 5000, 1_000_000, CONTROL_ACCOUNT, "alice")
        val secrets = UiTestSecrets().apply { write(official.tokenKey, session.encode(official)) }
        val engine = DeviceEngine().apply { ornovaDeviceId = CONTROL_PEER }
        engine.control.registered[official.id] = parseObject(controlProfileJson(official).replace("测试电脑", "HEI1491"))
        var phoneOnline = false
        engine.control.controlOverride = {
            if (it.text("op") != "list") null else """{"items":[
                {"device_id":"$CONTROL_LOCAL","display_name":"HEI1491","platform":"windows","online":true,"accepting_sessions":true,"lease_expires_at":1090},
                {"device_id":"$CONTROL_PEER","display_name":"24117RK2CC","platform":"android","online":$phoneOnline,"accepting_sessions":$phoneOnline,"lease_expires_at":${if (phoneOnline) 1090 else 999}}
            ]}"""
        }
        val ui = UiRuntime(engine, secrets, this, official, LocalDevice("HEI1491", "windows"), MediaTestPort(),
            clock = { 1_000_000L }, storageDispatcher = StandardTestDispatcher(testScheduler))
        try {
            ui.accounts.load(); runCurrent()
            ui.accounts.refreshAccounts(); runCurrent()
            ui.connections.reload(); runCurrent()
            ui.dispatch(UiAction.InitializeTailscale)
            val snapshot = ui.state.value
            val records = snapshot.projectDevices().map { it.device }
            val local = records.single { it.id == CONTROL_LOCAL }.copy(name = "旧名称", favorite = true, lastConnectedAt = 999_000L)
            for (mode in UiSessionMode.entries) {
                val rejected = assertIs<UiResult.Unavailable>(ui.dispatch(UiAction.ConnectDevice(local, mode)))
                assertEquals("self_target", rejected.code)
                assertNull(ui.state.value.pendingConnection)
            }
            for (action in listOf(UiAction.Discover(local), UiAction.PrepareReconnect(local, UiSessionMode.View))) {
                assertEquals("self_target", assertIs<UiResult.Unavailable>(ui.dispatch(action)).code)
            }
            assertEquals(0, engine.count("disconnect"))
            val oldPhone = records.single { it.id == CONTROL_PEER }
            assertIs<UiResult.Unavailable>(ui.dispatch(connect.copy(device = oldPhone)))
            assertNull(ui.state.value.pendingConnection)
            assertEquals(0, engine.count("routes"))
            assertEquals(0, engine.count("connect"))
            val phone = snapshot.deviceRows().single { !it.local }
            assertEquals(listOf("official", "ts"), phone.sourceKeys)
            assertEquals(setOf(oldPhone.trustKey, connect.device.trustKey), phone.memberKeys)
            assertEquals(TS_PEER, phone.device.id)
            assertEquals(TAILSCALE_IDENTITY, phone.device.profileId)
            // 查线期间官方来源恢复，不能替换旧请求的 TS 目标，也不能借已缓存线路继续拨号。
            engine.routesReady = CompletableDeferred()
            val pending = async { ui.dispatch(connect.copy(device = phone.device)) }
            runCurrent()
            phoneOnline = true
            ui.accounts.refreshAccounts(); runCurrent()
            engine.routesReady.complete(Unit)
            assertEquals("source_mismatch", assertIs<UiResult.Unavailable>(pending.await()).code)
            val routeId = ui.connections.state.value.routes.routes.single().id
            val cached = UiAction.Connect(phone.device, routeId, UiSessionMode.View, true)
            assertEquals("source_mismatch", assertIs<UiResult.Unavailable>(ui.dispatch(cached)).code)
            assertEquals(0, engine.count("connect"))
            val query = engine.requests.single { it.first == "routes" }.second
            assertEquals("[]", query["sources"].toString())
            assertEquals(TS_PEER, query.text("target_device_id"))
            phoneOnline = false
            ui.accounts.refreshAccounts(); runCurrent()
            assertIs<UiResult.Accepted>(ui.dispatch(connect.copy(device = phone.device)))
            runCurrent()
            assertEquals(TS_PEER, engine.requests.single { it.first == "connect" }.second.text("target_device_id"))
        } finally { ui.dispose() }
    }

    @Test fun accountChangeDuringRouteDiscoveryCancelsDialAndPreservesFailureCode() = runTest {
        withRuntime { ui, engine ->
            ui.connections.reload(); runCurrent()
            engine.routesReady = CompletableDeferred()
            val pending = async { ui.dispatch(connect) }
            runCurrent(); assertEquals(1, engine.count("routes"))
            engine.sameAccount = false
            ui.tunnels.refresh(); runCurrent()
            engine.routesReady.complete(Unit)
            assertEquals("permission_denied", assertIs<UiResult.Unavailable>(pending.await()).code)
            assertEquals("permission_denied", ui.state.value.pendingConnection?.failureCode)
            assertEquals(0, engine.count("connect"))
        }
    }

    @Test fun offlinePeerIsIdentifiedByFreshSnapshot() = runTest {
        withRuntime { ui, engine ->
            ui.connections.reload(); runCurrent()
            engine.online = false
            engine.routeErrors += "route_unavailable"
            assertEquals("device_offline", assertIs<UiResult.Unavailable>(ui.dispatch(connect)).code)
            assertEquals(1, engine.count("routes"))
            assertEquals(0, engine.count("connect"))
        }
    }
}
