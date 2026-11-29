// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionStoreTest {
    private class TestEngine : EnginePort {
        val calls = mutableListOf<String>()
        var currentStatus = "idle"
        var answer: suspend (String, String) -> String = { op, _ ->
            when (op) {
                "info" -> INFO
                "status" -> """{"status":"$currentStatus"}"""
                "disconnect" -> { currentStatus = "idle"; """{"status":"idle"}""" }
                else -> error("unsupported")
            }
        }
        override suspend fun request(operation: String, payload: String): String {
            calls += operation
            return answer(operation, payload)
        }
        override fun shutdown() = Unit
    }

    @Test
    fun handshakeFailureDoesNotClaimConnected() = runTest {
        val engine = TestEngine()
        val store = ConnectionStore(engine, this)
        store.reload(); runCurrent()
        val default = engine.answer
        engine.answer = { op, payload -> if (op == "connect") error("timeout") else default(op, payload) }
        store.connect("ornova://test-only-invitation"); runCurrent()
        assertEquals(LinkPhase.Failed, store.state.value.phase)
        assertEquals("timeout", store.state.value.notice?.code)
        assertNull(store.state.value.sessionId)
        assertFalse(store.state.value.busy)
    }

    @Test
    fun disconnectWaitsForLateNativeResultAndNeverRevivesSession() = runTest {
        val release = CompletableDeferred<Unit>()
        val engine = TestEngine()
        val store = ConnectionStore(engine, this)
        store.reload(); runCurrent()
        val default = engine.answer
        engine.answer = { op, payload ->
            if (op == "connect") withContext(NonCancellable) { release.await(); CONNECTED }
            else default(op, payload)
        }
        store.connect("ornova://test-only-invitation"); runCurrent()
        assertEquals(LinkPhase.Connecting, store.state.value.phase)
        store.disconnect(); runCurrent()
        assertEquals(LinkPhase.Stopping, store.state.value.phase)
        release.complete(Unit); runCurrent()
        assertEquals(LinkPhase.Idle, store.state.value.phase)
        assertEquals("disconnect", engine.calls.last())
        assertNull(store.state.value.peerDeviceId)
        assertFalse(store.state.value.busy)
    }

    @Test
    fun staleRefreshCannotOverwriteStoppingState() = runTest {
        val statusRelease = CompletableDeferred<Unit>()
        val disconnectRelease = CompletableDeferred<Unit>()
        val engine = TestEngine()
        val store = ConnectionStore(engine, this)
        store.reload(); runCurrent()
        val default = engine.answer
        engine.answer = { op, payload -> when (op) {
            "status" -> { statusRelease.await(); CONNECTED }
            "disconnect" -> { disconnectRelease.await(); """{"status":"idle"}""" }
            else -> default(op, payload)
        } }
        store.reload(); runCurrent()
        store.disconnect(); runCurrent()
        statusRelease.complete(Unit); runCurrent()
        assertEquals(LinkPhase.Stopping, store.state.value.phase)
        assertNull(store.state.value.peerDeviceId)
        disconnectRelease.complete(Unit); runCurrent()
        assertEquals(LinkPhase.Idle, store.state.value.phase)
    }

    @Test
    fun probeRequiresMatchingEchoAndMeasuredRtt() = runTest {
        val engine = TestEngine()
        val store = ConnectionStore(engine, this)
        store.reload(); runCurrent()
        val default = engine.answer
        engine.answer = { op, payload -> when (op) {
            "connect" -> CONNECTED
            "probe" -> """{"message":"hello","rtt_ms":12.5}"""
            else -> default(op, payload)
        } }
        store.connect("ornova://test-only-invitation"); runCurrent()
        store.probe("hello"); runCurrent()
        assertEquals(12.5, store.state.value.rttMs)
        assertEquals("hello", store.state.value.probeReply)
        store.probe("different"); runCurrent()
        assertEquals("invalid_response", store.state.value.notice?.code)
        assertNull(store.state.value.rttMs)
    }

    @Test
    fun incomingSessionAndExpiryComeFromEngineStatus() {
        val listening = ConnectionState(phase = LinkPhase.Listening, invite = "ornova://test-only", expiresAt = "1")
        val connected = listening.withStatus(parseObject(CONNECTED))
        assertEquals(LinkPhase.Connected, connected.phase)
        assertNull(connected.invite)
        val expired = listening.withStatus(parseObject("""{"status":"failed","error":{"code":"invitation_expired"}}"""))
        assertEquals("invitation_expired", expired.notice?.code)
        assertNull(expired.invite)
        assertTrue(expired.canStop)
    }

    companion object {
        private const val INFO = """{"version":"test","protocol":"ornova/0.2","device_id":"local","public_key":"public","transport":"quic-v1","capabilities":{"direct_udp":true,"backend_api":false},"status":"idle"}"""
        private const val CONNECTED = """{"status":"connected","protocol":"ornova/0.2","peer_public_key":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","transport":"quic-v1","session_id":"session","peer_device_id":"peer"}"""
    }
}
