// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.ui.integration.UiRuntime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TailnetListenFeedbackTest {
    @Test fun loggedInAndReadyHostStartsSameAccountListenerAndJoinsAutomatically() = runTest {
        val engine = TailnetTestEngine().apply {
            info = CONTROL_INFO.replace("\"direct_udp\":true", "\"direct_udp\":false,\"tailscale\":true")
            sessions[TS_SESSION] = tsView(role = "host")
        }
        val port = MediaTestPort()
        val runtime = UiRuntime(engine, UiTestSecrets(), this, mediaPlatform = port, clock = { 1_000_000 })
        try {
            runtime.start()
            runCurrent()
            advanceTimeBy(1_001)
            runCurrent()
            val listener = engine.calls.single { it.second.text("op") == "listen" }
            assertTrue(listener.second.flag("same_account_only"))
            assertTrue(runtime.state.value.tailnetHost.listening)
            assertFalse(engine.calls.any { it.second.text("op") == "accept" })
            assertEquals(TS_PEER, engine.calls.single { it.second.text("op") == "join_same_account" }.second.text("expected_peer_id"))
            engine.sessions[TS_SESSION] = tsView(state = "active", role = "host", revision = 3u)
            advanceTimeBy(2_001)
            runCurrent()
            assertEquals(MediaRole.Host, port.starts.single().role)
            assertTrue(runtime.state.value.account.controls.isEmpty())
        } finally { runtime.dispose() }
    }

    @Test fun listenerOnlyStartsForReadyHostAndRetriesTransientFailure() = runTest {
        val engine = TailnetTestEngine()
        val listener = TailnetHostStore(engine)
        listener.synchronize(loggedIn = false, hostAvailable = true)
        assertTrue(engine.calls.isEmpty())
        listener.synchronize(loggedIn = true, hostAvailable = false)
        assertEquals(1, engine.calls.size)
        assertEquals("listen", engine.calls.single().second.text("op"))
        assertTrue(engine.calls.single().second.flag("same_account_only"))
        assertTrue(engine.calls.single().second.flag("identity_only"))
        assertFalse(listener.state.listening)
        assertTrue(listener.state.sessions.isEmpty())
        engine.calls.clear()
        engine.listenFailure = "port_in_use"
        listener.synchronize(loggedIn = true, hostAvailable = true)
        assertFalse(listener.state.listening)
        assertEquals("port_in_use", listener.state.notice?.code)
        engine.listenFailure = null
        listener.synchronize(loggedIn = true, hostAvailable = true)
        assertTrue(listener.state.listening)
        assertNull(listener.state.notice)
        listener.synchronize(loggedIn = true, hostAvailable = false)
        assertFalse(listener.state.listening)
        assertTrue(listener.state.sessions.isEmpty())
        assertTrue(engine.calls.last().second.flag("identity_only"))
        listener.synchronize(loggedIn = true, hostAvailable = true)
        assertTrue(listener.state.listening)
        listener.synchronize(loggedIn = false, hostAvailable = true)
        assertFalse(listener.state.listening)
        assertTrue(listener.state.sessions.isEmpty())
    }
}
