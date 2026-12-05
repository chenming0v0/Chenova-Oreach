// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.ui.remotemount

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.SecretStore
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.session.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import kotlin.test.*

class RemoteTailnetPathTest {
    private val auth = MEDIA_AUTH.copy(source = MediaAuthorizationSource.Tailscale,
        peerDeviceId = "node-peer", tailnet = TailnetMediaIdentity("node", 7u, "100.64.0.1", "100.64.0.2", "远端电脑"))
    private fun snapshot(path: String): UiSnapshot {
        val raw = mediaSnapshot("streaming", 30u, 1_000_000u)
        val media = MediaUiState(authorization = auth).acceptOperation(parseObject(MEDIA_ACCEPTED))
            .snapshot(JsonObject(raw + ("route" to buildJsonObject { put("kind", "tailnet") })))
        val tunnel = readTailscale(parseObject(tunnelSnapshot().replace("\"path\":\"derp\"", "\"path\":\"$path\"")), TailscaleState(), 1_000_000)
        return UiSnapshot(media = media, tailscale = tunnel, nowMillis = 1_000_001)
    }

    @Test fun statisticsAndOperationPanelFollowDirectDerpAndPeerRelay() {
        for ((path, label) in listOf("direct" to "P2P 直连", "derp" to "DERP 中继", "peer_relay" to "节点中继")) {
            val current = snapshot(path).copy(connection = ConnectionState(activeRouteId = auth.routeId, activePath = "direct"))
            val info = current.remoteInfo()
            assertEquals("Tailscale · $label", current.remoteStatistics().transport)
            assertEquals("Tailscale · $label", info.path.operationSubtitle)
            assertEquals(path != "direct", info.relay)
            assertTrue(remoteStatisticsLines(info, RemoteRuntimeState(), current.remoteStatistics()).contains("Tailscale · $label"))
        }
    }

    @Test fun expiredFailedOrUnrelatedMeasurementsNeverClaimAPeerMode() {
        val current = snapshot("direct")
        val tunnel = current.tailscale
        val peer = tunnel.peers.single()
        val sample = assertNotNull(peer.latency)
        val invalid = listOf(
            current.copy(nowMillis = 1_030_001),
            current.copy(tailscale = tunnel.copy(loggedIn = false)),
            current.copy(tailscale = tunnel.copy(addresses = listOf("100.64.0.9"))),
        ) + listOf(
            peer.copy(id = "other"), peer.copy(online = false), peer.copy(targetIp = "100.64.0.3"),
            peer.copy(path = "unknown"), peer.copy(latency = null),
            peer.copy(latency = sample.copy(reachable = false)),
            peer.copy(latency = sample.copy(measurementState = "stale")),
            peer.copy(latency = sample.copy(targetId = "other")),
        ).map { current.copy(tailscale = tunnel.copy(peers = listOf(it))) }
        for (value in invalid) {
            assertNull(value.remoteTailnetPath())
            assertEquals("Tailscale · 路径待确认", value.remoteStatistics().transport)
            assertEquals("Tailscale · 等待实际路径", value.remoteInfo().path.operationSubtitle)
            assertFalse(value.remoteInfo().relay)
        }
    }

    @Test fun controlPlaneMediaCannotBorrowTheTailnetPath() {
        val current = snapshot("direct")
        assertNull(current.copy(media = current.media.copy(authorization = MEDIA_AUTH)).remoteTailnetPath())
    }

    @Test fun activeSessionProbesItsAddressRefreshesAndStopsWithTheMedia() = runTest {
        val engine = PathEngine()
        val runtime = UiRuntime(engine, Secrets(), this, mediaPlatform = MediaTestPort(), clock = { 1_000_000 + testScheduler.currentTime })
        try {
            runtime.tunnels.initialize(); runCurrent()
            val observer = backgroundScope.launch { runtime.observeRemoteTailnetPath() }
            runCurrent()
            assertTrue(engine.pings.isEmpty())
            runtime.media.authorized(auth); runCurrent()
            assertEquals(1, engine.pings.size)
            assertEquals("node-peer", engine.pings.single().text("peer_id"))
            assertEquals("100.64.0.2", engine.pings.single().text("ip"))
            assertEquals(2_000L, engine.pings.single().integer("timeout_ms"))
            assertEquals("Tailscale · P2P 直连", runtime.state.value.remoteStatistics().transport)
            engine.path = "derp"
            advanceTimeBy(5_000); runCurrent()
            assertEquals(2, engine.pings.size)
            assertEquals("Tailscale · DERP 中继", runtime.state.value.remoteStatistics().transport)
            runtime.media.stop(); runCurrent()
            val count = engine.pings.size
            advanceTimeBy(15_000); runCurrent()
            assertEquals(count, engine.pings.size)
            observer.cancel()
        } finally { runtime.dispose() }
    }

    @Test fun failedBackgroundProbeClearsTheModeWithoutStoppingRemoteVideo() = runTest {
        val engine = PathEngine()
        val runtime = UiRuntime(engine, Secrets(), this, mediaPlatform = MediaTestPort(), clock = { 1_000_000 + testScheduler.currentTime })
        try {
            runtime.tunnels.initialize(); runCurrent()
            val observer = backgroundScope.launch { runtime.observeRemoteTailnetPath() }
            runtime.media.authorized(auth); runCurrent()
            engine.fail = true
            advanceTimeBy(5_000); runCurrent()
            assertTrue(runtime.media.state.value.canPresent)
            assertTrue(runtime.tunnels.state.value.loggedIn)
            assertEquals("Tailscale · 路径待确认", runtime.state.value.remoteStatistics().transport)
            assertEquals("unknown", runtime.tunnels.state.value.peers.single().path)
            observer.cancel()
        } finally { runtime.dispose() }
    }

    private class PathEngine : EnginePort {
        val delegate = MediaTestEngine().apply {
            snapshot = JsonObject(mediaSnapshot("streaming", 30u, 1_000_000u) +
                ("route" to buildJsonObject { put("kind", "tailnet") }))
        }
        val pings = mutableListOf<JsonObject>()
        var path = "direct"
        var fail = false
        override suspend fun request(operation: String, payload: String): String {
            if (operation != "tailscale") return delegate.request(operation, payload)
            val request = parseObject(payload)
            if (request.text("op") != "ping") return tunnelSnapshot()
            pings += request
            if (fail) error("timeout")
            return """{"path":"$path","rtt_ms":8.0,"measured_at":1000000,"measurement_state":"ok","target_ip":"100.64.0.2"}"""
        }
        override fun shutdown() = Unit
    }

    private class Secrets : SecretStore {
        private val values = mutableMapOf<String, String>()
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun delete(key: String) { values.remove(key) }
    }
}
