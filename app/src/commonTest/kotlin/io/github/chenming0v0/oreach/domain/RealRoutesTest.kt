// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RealRoutesTest {
    private class Engine : EnginePort {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        var routes = realRouteJson()
        var connect = controlConnected()
        var routesWait: CompletableDeferred<Unit>? = null
        override suspend fun request(operation: String, payload: String): String {
            calls += operation to parseObject(payload)
            return when (operation) {
                "info" -> CONTROL_INFO
                "status", "disconnect" -> """{"status":"idle"}"""
                "routes" -> { routesWait?.await(); routes }
                "connect" -> connect
                else -> error("unsupported")
            }
        }
        override fun shutdown() = Unit
    }

    @Test fun discoveryKeepsOpaqueIdAndServerLatencyAndConnectUsesOnlySelectedRoute() = runTest {
        val engine = Engine()
        val store = ConnectionStore(engine, this, nowMillis = { 1_000_000 })
        store.reload(); runCurrent(); store.updateRoutes(controlAccount())
        store.discoverRoutes(CONTROL_PEER); runCurrent()
        val route = store.state.value.routes.routes.single()
        assertEquals("opaque-engine-route", route.id)
        assertEquals(LatencyTarget.Server, route.latency?.target)
        assertEquals("https://home.example", route.latency?.targetId)
        store.selectRoute(route.id); store.connectTarget(CONTROL_PEER); runCurrent()
        val payload = engine.calls.single { it.first == "connect" }.second
        assertEquals(setOf("route_id", "target_device_id", "bind_addr"), payload.keys)
        assertEquals(route.id, payload.text("route_id"))
        assertEquals(LinkPhase.Connected, store.state.value.phase)
        assertEquals("home", store.state.value.authenticatedPeer?.device?.profileId)
        assertNull(store.state.value.latency)
    }

    @Test fun expiredExplicitSelectionNeverFallsBackAfterRefresh() = runTest {
        val engine = Engine()
        var now = 1_000_000L
        val store = ConnectionStore(engine, this, nowMillis = { now })
        store.reload(); runCurrent(); store.updateRoutes(controlAccount())
        store.discoverRoutes(CONTROL_PEER); runCurrent(); store.selectRoute("opaque-engine-route")
        now = 1_030_000
        store.connectTarget(CONTROL_PEER); runCurrent()
        assertEquals("route_expired", store.state.value.notice?.code)
        assertFalse(engine.calls.any { it.first == "connect" })
        now = 1_000_001
        engine.routes = realRouteJson(id = "new-opaque-id")
        store.discoverRoutes(CONTROL_PEER); runCurrent()
        assertEquals("opaque-engine-route", store.state.value.routes.selectedId)
        store.connectTarget(CONTROL_PEER); runCurrent()
        assertFalse(engine.calls.any { it.first == "connect" })
        store.selectRoute("new-opaque-id"); engine.connect = controlConnected("new-opaque-id")
        store.connectTarget(CONTROL_PEER); runCurrent()
        assertEquals("new-opaque-id", engine.calls.last { it.first == "connect" }.second.text("route_id"))
    }

    @Test fun sourceTargetAndUnexpectedGrantAreRejected() {
        fun failure(raw: String) = assertFailsWith<InputFailure> { readRoutes(parseObject(raw), CONTROL_PEER, listOf(CONTROL_PROFILE), false) }
        assertEquals("source_mismatch", failure(realRouteJson(source = "official")).code)
        assertEquals("source_mismatch", failure(realRouteJson().replace(CONTROL_PEER, "another-device")).code)
        assertEquals("source_mismatch", failure(realRouteJson().replace("https://home.example\",\"measurement", "https://other.example\",\"measurement")).code)
        assertEquals("invalid_response", failure(realRouteJson().replace("diagnostic_echo", "media_session")).code)
        assertEquals("route_expired", failure(realRouteJson(expires = 1_031_000)).code)
    }

    @Test fun changedTargetOrLogoutDiscardsLateRoutes() = runTest {
        val engine = Engine()
        val store = ConnectionStore(engine, this, nowMillis = { 1_000_000 })
        store.reload(); runCurrent(); store.updateRoutes(controlAccount())
        val release = CompletableDeferred<Unit>(); engine.routesWait = release
        store.discoverRoutes(CONTROL_PEER); runCurrent()
        store.invalidateRoutes(); release.complete(Unit); runCurrent()
        assertNull(store.state.value.routeTarget)
        assertFalse(store.state.value.routes.routes.any { it.id == "opaque-engine-route" })
        store.discoverRoutes(CONTROL_PEER); runCurrent()
        store.updateRoutes(AccountState()); store.connectTarget(CONTROL_PEER); runCurrent()
        assertFalse(engine.calls.any { it.first == "connect" })
    }

    @Test fun mismatchedConnectSourceClosesNativeConnection() = runTest {
        val engine = Engine(); engine.connect = controlConnected().replace("self_hosted", "official")
        val store = ConnectionStore(engine, this, nowMillis = { 1_000_000 })
        store.reload(); runCurrent(); store.updateRoutes(controlAccount()); store.discoverRoutes(CONTROL_PEER); runCurrent()
        store.connectTarget(CONTROL_PEER); runCurrent()
        assertEquals("disconnect", engine.calls.last().first)
        assertEquals("source_mismatch", store.state.value.notice?.code)
        assertNull(store.state.value.authenticatedPeer)
    }

    @Test fun rememberedPinIsLoadedFromRouteProfileRatherThanAnotherSelectedRecord() = runTest {
        val engine = Engine(); val secrets = UiTestSecrets()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val trust = PeerTrustStore(secrets, dispatcher)
        trust.remember(AuthenticatedPeer(SavedDevice(CONTROL_PEER, "家里", "home"), CONTROL_PEER, PEER_KEY_A, CONTROL_SESSION))
        trust.remember(AuthenticatedPeer(SavedDevice(CONTROL_PEER, "另一服务器", "other"), CONTROL_PEER, PEER_KEY_B, CONTROL_SESSION))
        val store = ConnectionStore(engine, this, secrets, dispatcher, { 1_000_000 })
        store.reload(); runCurrent(); store.updateRoutes(controlAccount())
        store.selectDevice(SavedDevice(CONTROL_PEER, "另一服务器", "other"))
        store.discoverRoutes(CONTROL_PEER); runCurrent(); store.selectRoute("opaque-engine-route")
        store.connectTarget(CONTROL_PEER); runCurrent()
        assertEquals(PEER_KEY_A, engine.calls.single { it.first == "connect" }.second.text("expected_peer_public_key"))
        assertEquals("home", store.state.value.authenticatedPeer?.device?.profileId)
    }
}
