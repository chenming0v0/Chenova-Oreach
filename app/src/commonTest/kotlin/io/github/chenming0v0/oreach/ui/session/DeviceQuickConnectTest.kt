// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.ui.session

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.*

class DeviceQuickConnectTest {
    private class DeviceEngine : EnginePort {
        val delegate = PreconnectRetryEngine()
        val requests = mutableListOf<Pair<String, JsonObject>>()
        var infoReady = CompletableDeferred(Unit)
        var stopped = CompletableDeferred(Unit)
        var routesReady = CompletableDeferred(Unit)
        var signedIn = true
        var online = true
        var snapshotFailure: String? = null
        val routeErrors = mutableListOf<String>()

        override suspend fun request(operation: String, payload: String): String {
            val fields = parseObject(payload)
            requests += operation to fields
            when (operation) {
                "info" -> infoReady.await()
                "disconnect" -> stopped.await()
                "tailscale" -> {
                    if (fields.text("op") == "logout") signedIn = false
                    if (fields.text("op") == "snapshot") snapshotFailure?.let { throw InputFailure(it) }
                    return tunnelSnapshot(signedIn).replace("\"online\":true", "\"online\":$online")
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
