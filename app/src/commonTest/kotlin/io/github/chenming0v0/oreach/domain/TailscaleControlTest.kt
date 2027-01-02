// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal fun tunnelSnapshot(loggedIn: Boolean = true, name: String = "actual-user", url: String = "") =
    """{"logged_in":$loggedIn,"display_name":"$name","login_url":"$url","backend_state":"${if (loggedIn) "Running" else "NeedsLogin"}","local_addresses":["100.64.0.1"],"self":{"id":"node-local","name":"ts-user-mofo"},"peers":[{"id":"node-peer","name":"实际电脑-mofo","addresses":["100.64.0.2"],"online":true,"same_account":true,"path":"derp","rtt_ms":25.5,"measured_at":1000000,"measurement_state":"ok","derp_region":"test-region","target_ip":"100.64.0.2"},{"id":"unrelated-peer","name":"私人设备","addresses":["100.64.0.3"],"online":true,"path":"unknown","measurement_state":"unmeasured"}]}"""

@OptIn(ExperimentalCoroutinesApi::class)
class TailscaleControlTest {
    private class Engine : EnginePort {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        var response = tunnelSnapshot(false, "", "https://login.tailscale.com/a/test")
        var failure: String? = null
        override suspend fun request(operation: String, payload: String): String {
            val request = parseObject(payload); calls += operation to request
            failure?.let { error(it) }
            return when (operation) {
                "info" -> CONTROL_INFO
                "status", "disconnect" -> """{"status":"idle"}"""
                "tailscale" -> response
                "routes" -> """{"target_device_id":"node-peer","generated_at":1000000,"routes":[{"route_id":"ts-opaque","target_device_id":"node-peer","source":"tailscale","name":"实际电脑","path":"derp","available":true,"expires_at":1030000,"grant":"transport_socket","latency":{"target":"device","target_id":"node-peer","measurement_state":"ok","rtt_ms":25.5,"measured_at":1000000}}]}"""
                "connect" -> """{"status":"transport_ready","route_id":"ts-opaque","source":"tailscale","path":"derp","peer_id":"node-peer","transport":"tailscale","media_ready":false}"""
                else -> error("unsupported")
            }
        }
        override fun shutdown() = Unit
    }

    @Test fun initializeUsesTrustedConfigurationAndLoginUrlDoesNotCountAsLogin() = runTest {
        val engine = Engine(); val store = TailscaleStore(engine, this, { 1_000_000 })
        store.initialize(); runCurrent()
        assertEquals(setOf("op"), engine.calls.single().second.keys)
        assertTrue(store.state.value.initialized)
        assertFalse(store.state.value.loggedIn); assertNull(store.state.value.identity)
        assertEquals("https://login.tailscale.com/a/test", store.state.value.loginUrl)
        store.loginInteractive(); runCurrent()
        assertEquals("login_interactive", engine.calls.last().second.text("op"))
        engine.response = tunnelSnapshot(); store.refresh(); runCurrent()
        assertEquals("actual-user", store.state.value.identity?.username)
        assertNull(store.state.value.loginUrl)
        assertEquals(LatencyTarget.Device, store.state.value.peers.single().latency?.target)
        assertEquals("100.64.0.2", store.state.value.peers.single().targetIp)
    }

    @Test fun onlyOreachSuffixedPeersAreExposed() {
        val state = readTailscale(parseObject(tunnelSnapshot()), TailscaleState(), 1_000_000)
        assertEquals("ts-user-mofo", state.selfName)
        assertEquals(listOf("node-peer"), state.peers.map { it.id })
        assertEquals(true, state.peers.single().sameAccount)
    }

    @Test fun tailscaleMembershipRequiresAnExplicitBoolean() {
        fun parseWith(field: String) = readTailscale(parseObject(tunnelSnapshot().replace("\"same_account\":true,", field)),
            TailscaleState(), 1_000_000).peers.single().sameAccount
        assertNull(parseWith(""))
        assertNull(parseWith("\"same_account\":\"true\","))
        assertEquals(false, parseWith("\"same_account\":false,"))
    }

    @Test fun renameSelfSendsTheTailscaleHostname() = runTest {
        val engine = Engine(); engine.response = tunnelSnapshot()
        val store = TailscaleStore(engine, this)
        store.renameSelf("renamed-host"); runCurrent()
        val request = engine.calls.single().second
        assertEquals("rename", request.text("op"))
        assertEquals("renamed-host-mofo", request.text("hostname"))
        assertEquals("ts-user-mofo", store.state.value.selfName)
    }

    @Test fun hostnameKeepsOneSuffixAndFitsUtf8Limit() {
        assertEquals("my-pc-mofo", tailscaleHostname(" my-pc "))
        assertEquals("my-pc-mofo", tailscaleHostname("my-pc-mofo"))
        assertEquals("my-pc-mofo", tailscaleHostname("my-pc-MOFO"))
        assertEquals("my-pc-mofo", tailscaleHostname("my-pc-mofo-mofo"))
        assertEquals("", tailscaleHostname("  "))
        assertEquals("a".repeat(58) + "-mofo", tailscaleHostname("a".repeat(63)))
        assertEquals("a".repeat(57) + "-mofo", tailscaleHostname("a".repeat(57) + "电脑"))
        assertEquals("电".repeat(19) + "-mofo", tailscaleHostname("电".repeat(30)))
    }

    @Test fun hostnameFilterDoesNotAcceptEmbeddedSuffixOrOldTag() {
        val raw = tunnelSnapshot().replace("实际电脑-mofo", "实际电脑-mofo-backup")
        assertTrue(readTailscale(parseObject(raw), TailscaleState(), 1_000_000).peers.isEmpty())
        val legacyTag = tunnelSnapshot().replace("实际电脑-mofo", "实际电脑")
            .replace("\"id\":\"node-peer\"", "\"tags\":[\"tag:mofo-remote\"],\"id\":\"node-peer\"")
        assertTrue(readTailscale(parseObject(legacyTag), TailscaleState(), 1_000_000).peers.isEmpty())
        val upperCase = tunnelSnapshot().replace("实际电脑-mofo", "实际电脑-MOFO")
        assertEquals(listOf("node-peer"), readTailscale(parseObject(upperCase), TailscaleState(), 1_000_000).peers.map { it.id })
    }

    @Test fun missingPlatformConfigurationShowsSpecificFailureWithoutInventedIdentity() = runTest {
        val engine = Engine(); engine.failure = "permission_denied"
        val store = TailscaleStore(engine, this)
        store.initialize(); runCurrent()
        assertFalse(store.state.value.loggedIn); assertFalse(store.state.value.initialized)
        assertNull(store.state.value.identity)
        assertTrue(store.state.value.notice!!.message.contains("可信原生库"))
    }

    @Test fun authKeyPingAndLogoutFollowNativeFieldContract() = runTest {
        val engine = Engine(); engine.response = tunnelSnapshot()
        val store = TailscaleStore(engine, this, { 1_000_000 })
        store.loginAuthKey("one-use-auth-key"); runCurrent()
        assertEquals("one-use-auth-key", engine.calls.last().second.text("auth_key"))
        assertFalse(store.state.value.toString().contains("one-use-auth-key"))
        engine.response = """{"path":"direct","rtt_ms":8.25,"measured_at":1000000,"measurement_state":"ok","target_ip":"100.64.0.2"}"""
        store.ping("node-peer"); runCurrent()
        assertEquals("node-peer", engine.calls.last().second.text("peer_id"))
        assertEquals("direct", store.state.value.peers.single().path)
        assertEquals(8.25, store.state.value.peers.single().latency?.milliseconds)
        engine.response = tunnelSnapshot(false, "")
        store.logout(); runCurrent()
        assertFalse(store.state.value.loggedIn); assertTrue(store.state.value.peers.isEmpty()); assertNull(store.state.value.identity)
    }

    @Test fun tailscaleTransportReadyNeverBecomesAuthenticatedDiagnosticOrStreaming() = runTest {
        val engine = Engine(); val store = ConnectionStore(engine, this, nowMillis = { 1_000_000 })
        store.reload(); runCurrent()
        val ts = readTailscale(parseObject(tunnelSnapshot()), TailscaleState(), 1_000_000)
        store.updateRoutes(AccountState(), ts)
        store.discoverRoutes("node-peer", "47998", "udp"); runCurrent()
        val request = engine.calls.single { it.first == "routes" }.second
        assertEquals(47998L, request.integer("tailscale_port")); assertEquals("udp", request.text("tailscale_network"))
        store.selectRoute("ts-opaque"); store.connectTarget("node-peer"); runCurrent()
        assertEquals(LinkPhase.TransportReady, store.state.value.phase)
        assertNull(store.state.value.authenticatedPeer); assertNull(store.state.value.sessionId)
        assertEquals("node-peer", store.state.value.peerDeviceId)
        assertFalse(engine.calls.single { it.first == "connect" }.second.containsKey("expected_peer_public_key"))
    }

    @Test fun failedPeerPingKeepsVerifiedIdentityAndMarksOnlyPeerUnreachable() = runTest {
        val engine = Engine(); engine.response = tunnelSnapshot()
        val store = TailscaleStore(engine, this, { 1_000_000 })
        store.initialize(); runCurrent(); engine.failure = "timeout"
        store.ping("node-peer"); runCurrent()
        assertTrue(store.state.value.loggedIn)
        assertEquals("actual-user", store.state.value.identity?.username)
        assertEquals(false, store.state.value.peers.single().latency?.reachable)
    }

    @Test fun restoredPinnedIdentityWaitsForRealTailscaleSnapshot() = runTest {
        val engine = Engine(); val secrets = UiTestSecrets()
        ProfileRepository(secrets).pinIdentity(TAILSCALE_IDENTITY)
        val accounts = AccountStore(engine, secrets, this, StandardTestDispatcher(testScheduler), { 1_000_000 })
        accounts.load(); runCurrent(); accounts.expireIdentities(); runCurrent()
        assertEquals(TAILSCALE_IDENTITY, accounts.state.value.pinnedIdentityId)
        assertNull(accounts.state.value.displayIdentity)
        accounts.updateTailscale(readTailscale(parseObject(tunnelSnapshot()), TailscaleState(), 1_000_000).identity)
        assertEquals(TAILSCALE_IDENTITY, accounts.state.value.displayIdentity?.id)
    }

    @Test fun nativeMeasurementStaleStateIsPreservedAndLogoutFallsBackFromPinnedTsIdentity() = runTest {
        val sample = readMeasurement(parseObject("""{"measurement_state":"stale","rtt_ms":8.0,"measured_at":1000000}"""), LatencyTarget.Device, "node")!!
        assertTrue(sample.label(1_000_001).contains("已过期"))
        val engine = Engine(); val secrets = UiTestSecrets()
        val accounts = AccountStore(engine, secrets, this, StandardTestDispatcher(testScheduler), { 1_000_000 })
        accounts.updateTailscale(readTailscale(parseObject(tunnelSnapshot()), TailscaleState(), 1_000_000).identity)
        accounts.pinIdentity(TAILSCALE_IDENTITY); runCurrent()
        assertEquals(TAILSCALE_IDENTITY, accounts.state.value.displayIdentity?.id)
        accounts.updateTailscale(null); runCurrent()
        assertNull(accounts.state.value.pinnedIdentityId); assertNull(accounts.state.value.displayIdentity)
        assertFalse(secrets.values.containsKey("display-identity"))
    }

    @Test fun refreshSelectsRefreshOrSnapshotOp() = runTest {
        val engine = Engine(); engine.response = tunnelSnapshot()
        val store = TailscaleStore(engine, this, { 1_000_000 })
        store.refresh(); runCurrent()
        assertEquals("refresh", engine.calls.last().second.text("op"))
        store.refresh(forceProbe = false); runCurrent()
        assertEquals("snapshot", engine.calls.last().second.text("op"))
        store.refresh(forceProbe = true); runCurrent()
        assertEquals("refresh", engine.calls.last().second.text("op"))
    }
}
