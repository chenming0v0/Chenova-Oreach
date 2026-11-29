// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RouteSelectionTest {
    private val info = EngineInfo("test", "ornova/0.1", "local", "key", mapOf("direct_udp" to true))

    @Test fun configuredOrEvenLoggedInServerDoesNotFabricateADialableRoute() {
        val profile = ServerProfile("p", "家里", "https://example.test")
        val account = AccountState(profiles = listOf(profile), identities = listOf(
            LoginIdentity("p", IdentitySource.SelfHosted, "家里", "alice", "a", 1)),
            servers = mapOf("p" to ServerSnapshot(relaySupported = true)))
        val routes = availableRoutes(account, info)
        assertEquals(listOf("direct"), routes.filter { it.available }.map { it.id })
        val selection = RouteSelection(routes)
        assertEquals(selection, selection.choose("server:p"))
        assertEquals("direct", selection.effective()?.id)
        assertTrue(routes.first { it.id == "server:p" }.reason.contains("注册"))
    }

    @Test fun explicitPathDoesNotSilentlyFallBackWhenUnavailable() {
        val routes = availableRoutes(AccountState(), info)
        val selected = RouteSelection(routes).choose("direct")
        assertEquals("direct", selected.selectedId)
        val unavailable = selected.copy(routes = routes.map { it.copy(available = false) })
        assertNull(unavailable.effective())
        assertNull(unavailable.choose(null).effective())
    }

    @Test fun deviceBoundRouteCannotBeUsedForADifferentTarget() {
        val route = ConnectionRoute("peer", "TS peer", RouteSource.Tailscale, "direct", true, "可用", targetDeviceId = "a")
        val selection = RouteSelection(listOf(route), "peer")
        assertNull(selection.effective("b"))
        assertEquals(route, selection.effective("a"))
    }

    @Test fun selectedDirectRouteCallsRealEngineContractAndOnlyChangesNextConnection() = runTest {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val engine = object : EnginePort {
            override suspend fun request(operation: String, payload: String): String {
                calls += operation to parseObject(payload)
                return when (operation) {
                    "info" -> INFO
                    "status" -> """{"status":"idle"}"""
                    "connect" -> CONNECTED
                    else -> error("unsupported")
                }
            }
            override fun shutdown() = Unit
        }
        val store = ConnectionStore(engine, this)
        store.reload(); runCurrent()
        store.selectRoute("direct")
        store.connect("ornova://real-contract-test"); runCurrent()
        val request = calls.first { it.first == "connect" }.second
        assertEquals(setOf("invite"), request.keys)
        assertEquals("ornova://real-contract-test", request.text("invite"))
        assertEquals(LinkPhase.Connected, store.state.value.phase)
        val count = calls.size
        store.selectRoute(null)
        assertEquals(count, calls.size)
        assertEquals("session", store.state.value.sessionId)
        assertEquals("Ornova 直连", store.state.value.activeRouteName)
    }

    @Test fun mismatchedDeviceIdDisconnectsBeforeReportingSuccess() = runTest {
        val operations = mutableListOf<String>()
        val engine = object : EnginePort {
            override suspend fun request(operation: String, payload: String): String {
                operations += operation
                return when (operation) {
                    "info" -> INFO
                    "status", "disconnect" -> """{"status":"idle"}"""
                    "connect" -> CONNECTED
                    else -> error("unsupported")
                }
            }
            override fun shutdown() = Unit
        }
        val store = ConnectionStore(engine, this)
        store.reload(); runCurrent()
        store.connect("ornova://test", "wrong-peer"); runCurrent()
        assertEquals("disconnect", operations.last())
        assertEquals("identity_changed", store.state.value.notice?.code)
        assertFalse(store.state.value.phase == LinkPhase.Connected)
        assertNull(store.state.value.sessionId)
    }

    @Test fun negotiatedTransportComesFromEngineInfo() = runTest {
        val engine = object : EnginePort {
            override suspend fun request(operation: String, payload: String): String = when (operation) {
                "info" -> INFO
                "status" -> """{"status":"idle"}"""
                "connect" -> CONNECTED
                else -> error("unsupported")
            }
            override fun shutdown() = Unit
        }
        val store = ConnectionStore(engine, this)
        store.reload(); runCurrent()
        store.connect("ornova://invite/v1#test"); runCurrent()
        assertEquals("quic-v1", store.state.value.info?.transport)
        assertEquals(LinkPhase.Connected, store.state.value.phase)
    }

    @Test fun changingTargetWhileProbeIsRunningDiscardsLateMeasurement() = runTest {
        val release = CompletableDeferred<Unit>()
        val engine = object : EnginePort {
            override suspend fun request(operation: String, payload: String): String = when (operation) {
                "info" -> INFO
                "status" -> """{"status":"idle"}"""
                "connect" -> CONNECTED
                "probe" -> { release.await(); """{"message":"hello","rtt_ms":8.5}""" }
                else -> error("unsupported")
            }
            override fun shutdown() = Unit
        }
        val store = ConnectionStore(engine, this)
        store.reload(); runCurrent(); store.connect("ornova://test"); runCurrent()
        store.probe("hello"); runCurrent()
        store.clearTargetLatency()
        release.complete(Unit); runCurrent()
        assertNull(store.state.value.latency)
        assertNull(store.state.value.rttMs)
        assertEquals(LinkPhase.Connected, store.state.value.phase)
    }

    companion object {
        private const val INFO = """{"version":"test","protocol":"ornova/0.2","device_id":"local","public_key":"key","transport":"quic-v1","capabilities":{"direct_udp":true}}"""
        private const val CONNECTED = """{"status":"connected","protocol":"ornova/0.2","peer_public_key":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","transport":"quic-v1","session_id":"session","peer_device_id":"peer"}"""
    }
}
