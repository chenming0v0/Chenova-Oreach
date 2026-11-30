// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LatencyTest {
    @Test fun latencySeparatesServerAndDeviceAndExpires() {
        val unmeasured = LatencySample(LatencyTarget.Server, "profile", 1_000)
        assertEquals("待测速", unmeasured.label(1_001))
        assertFalse(unmeasured.label(1_001).contains("0 ms"))
        val server = LatencySample(LatencyTarget.Server, "profile", 1_000, 12.5)
        assertEquals("12.5 ms", server.label(10_000))
        assertEquals(LatencyTarget.Server, server.target)
        assertEquals("12.5 ms · 已过期", server.label(31_001))
        assertTrue(server.stale(999))
        val failed = LatencySample(LatencyTarget.Device, "peer", 1_000, reachable = false, sessionId = "s")
        assertEquals("不可达", failed.label(2_000))
        assertFalse(failed.reachable)
        assertNull(ConnectionState().latency)
    }
    @Test fun changedPeerOrSessionCannotInheritOldRtt() {
        val state = ConnectionState(phase = LinkPhase.Connected, peerDeviceId = "a", sessionId = "one", rttMs = 15.0,
            latency = LatencySample(LatencyTarget.Device, "a", 1000, 15.0, sessionId = "one"))
        assertNull(state.withStatus(parseObject("""{"status":"connected","protocol":"ornova/0.2","transport":"quic-v1","peer_public_key":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","peer_device_id":"b","session_id":"two"}""")).latency)
        assertNull(state.withStatus(parseObject("""{"status":"connected","protocol":"ornova/0.2","transport":"quic-v1","peer_public_key":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","peer_device_id":"a","session_id":"two"}""")).rttMs)
        assertEquals(state.latency, state.withStatus(parseObject("""{"status":"connected","protocol":"ornova/0.2","transport":"quic-v1","peer_public_key":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","peer_device_id":"a","session_id":"one"}""")).latency)
        assertNull(state.withStatus(parseObject("""{"status":"idle"}""")).latency)
    }
    @Test fun expiredLeaseDoesNotRemainOnline() {
        val device = RemoteDevice("p", "d", "电脑", "windows", true, true, 100)
        assertTrue(device.onlineAt(99))
        assertFalse(device.onlineAt(100))
    }
}
