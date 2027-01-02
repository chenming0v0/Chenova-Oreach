// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class TailnetApprovalTest {
    @Test fun refreshReadsActualListenerAfterRestartOrUnexpectedStop() = runTest {
        val h = tailnetHarness(); val inbox = TailnetApprovalStore(h.engine, h.links, this, { h.now })
        inbox.updateTailscale(tsTunnel())
        h.engine.actualListening = true
        inbox.refresh(); runCurrent()
        assertTrue(inbox.state.value.listening)
        assertEquals("100.64.0.1:46980", inbox.state.value.address)
        assertFalse(h.engine.calls.any { it.second.text("op") == "listen" })
        h.engine.actualListening = false
        inbox.refresh(); runCurrent()
        assertFalse(inbox.state.value.listening)
        assertNull(inbox.state.value.address)
    }

    @Test fun unreachableTailnetServiceHasActionableMessage() {
        val notice = noticeFor(InputFailure("tailnet_service_unreachable"))
        assertEquals("tailnet_service_unreachable", notice.code)
        assertFalse(notice.message.contains("允许 Tailscale 远程协助"))
        assertContains(notice.message, "已打开辰夕易达")
        assertContains(notice.message, "访问规则")
    }

    @Test fun timedOutTailnetServiceHasActionableMessage() {
        val notice = noticeFor(InputFailure("tailnet_service_timeout"))
        assertEquals("tailnet_service_timeout", notice.code)
        assertFalse(notice.message.contains("允许 Tailscale 远程协助"))
        assertContains(notice.message, "已打开辰夕易达")
        assertContains(notice.message, "访问规则")
    }

    @Test fun loginAndInboxQueryNeverListenOrApproveAutomatically() = runTest {
        val h = tailnetHarness(); val inbox = TailnetApprovalStore(h.engine, h.links, this, { h.now })
        inbox.updateTailscale(tsTunnel()); inbox.refresh(); runCurrent()
        assertFalse(inbox.state.value.listening)
        assertEquals(listOf("sessions"), h.engine.calls.filter { it.first == "tailnet_media" }.map { it.second.text("op") })
        assertTrue(h.port.starts.isEmpty())
    }
    @Test fun explicitListenAndHostConsentBindPeerRevisionAndLocalRoute() = runTest {
        val h = tailnetHarness(); val inbox = TailnetApprovalStore(h.engine, h.links, this, { h.now })
        inbox.updateTailscale(tsTunnel()); inbox.listen(); runCurrent()
        assertTrue(inbox.state.value.listening)
        h.engine.sessions[TS_SESSION] = tsView(role = "host", route = "host-local-route")
        inbox.refresh(); runCurrent()
        assertFalse(h.engine.calls.any { it.second.text("op") == "accept" })
        inbox.approve(inbox.state.value.sessions.single()); runCurrent()
        val accept = h.engine.calls.single { it.second.text("op") == "accept" }
        assertEquals("tailnet_media", accept.first); assertEquals(TS_PEER, accept.second.text("expected_peer_id"))
        assertEquals(1L, accept.second.integer("expected_revision")); assertTrue(accept.second.flag("user_confirmed"))
        assertEquals("media_session", accept.second.text("expected_grant")); assertFalse("profile_id" in accept.second)
        assertEquals("accepted", h.links.state.value.tailnetSession?.state); assertTrue(h.port.starts.isEmpty())
        h.engine.sessions[TS_SESSION] = tsView("active", "host", route = "host-local-route", revision = 3u)
        h.engine.snapshotPhase = "preparing_host"; h.links.reload(); runCurrent()
        assertEquals(MediaRole.Host, h.port.starts.single().role)
        assertEquals("host-local-route", h.port.starts.single().routeId)
        assertEquals(MediaPhase.PreparingHost, h.media.state.value.phase); assertFalse(h.media.state.value.firstFrame)
        assertFalse(h.engine.calls.any { it.first == "control_plane" })
    }
    @Test fun changedRevisionAndTerminalRefreshInvalidateOldRequest() = runTest {
        val h = tailnetHarness(); val inbox = TailnetApprovalStore(h.engine, h.links, this, { h.now })
        inbox.updateTailscale(tsTunnel()); inbox.listen(); runCurrent()
        h.engine.sessions[TS_SESSION] = tsView(role = "host"); inbox.refresh(); runCurrent()
        val oldRequest = inbox.state.value.sessions.single()
        h.engine.sessions[TS_SESSION] = tsView("expired", "host", revision = 2u); inbox.refresh(); runCurrent()
        inbox.approve(oldRequest); runCurrent()
        assertEquals("stale_generation", inbox.state.value.notice?.code)
        assertFalse(h.engine.calls.any { it.second.text("op") == "accept" })
    }
    @Test fun expiredRequestCannotBeAccepted() = runTest {
        val h = tailnetHarness(); val inbox = TailnetApprovalStore(h.engine, h.links, this, { h.now })
        inbox.updateTailscale(tsTunnel()); inbox.listen(); runCurrent()
        h.engine.sessions[TS_SESSION] = tsView(role = "host"); inbox.refresh(); runCurrent()
        h.now = 1_061_000
        inbox.approve(inbox.state.value.sessions.single()); runCurrent()
        assertEquals("stale_generation", inbox.state.value.notice?.code)
        assertFalse(h.engine.calls.any { it.second.text("op") == "accept" })
    }
    @Test fun rejectUsesRealTailnetFieldsAndRemainsTerminal() = runTest {
        val h = tailnetHarness(); val inbox = TailnetApprovalStore(h.engine, h.links, this, { h.now })
        inbox.updateTailscale(tsTunnel()); inbox.listen(); runCurrent()
        h.engine.sessions[TS_SESSION] = tsView(role = "host"); inbox.refresh(); runCurrent()
        inbox.reject(inbox.state.value.sessions.single()); runCurrent()
        val request = h.engine.calls.single { it.second.text("op") == "reject" }.second
        assertEquals(setOf("op", "session_id", "expected_revision", "expected_peer_id"), request.keys)
        assertEquals("rejected", inbox.state.value.sessions.single().state)
        inbox.approve(inbox.state.value.sessions.single()); assertEquals("stale_generation", inbox.state.value.notice?.code)
        assertTrue(h.port.starts.isEmpty())
    }
    @Test fun oldInboxReadAfterLogoutCannotRestoreListenerOrRequests() = runTest {
        val h = tailnetHarness(); val inbox = TailnetApprovalStore(h.engine, h.links, this, { h.now })
        inbox.updateTailscale(tsTunnel()); inbox.listen(); runCurrent()
        h.engine.sessions[TS_SESSION] = tsView(role = "host"); h.engine.listWait = CompletableDeferred()
        inbox.refresh(); runCurrent(); inbox.updateTailscale(tsTunnel().copy(loggedIn = false))
        h.engine.listWait!!.complete(Unit); runCurrent()
        assertFalse(inbox.state.value.listening); assertTrue(inbox.state.value.sessions.isEmpty())
    }
    @Test fun stopBusyKeepsListenerOwnerStateUntilRetry() = runTest {
        val h = tailnetHarness(); val inbox = TailnetApprovalStore(h.engine, h.links, this, { h.now })
        inbox.updateTailscale(tsTunnel()); inbox.listen(); runCurrent()
        h.engine.stopBusy = true; inbox.stop(); runCurrent()
        assertTrue(inbox.state.value.listening); assertTrue(inbox.state.value.stopping)
        assertEquals("busy", inbox.state.value.notice?.code)
        h.engine.stopBusy = false; inbox.stop(); runCurrent()
        assertFalse(inbox.state.value.listening); assertFalse(inbox.state.value.stopping); assertNull(inbox.state.value.address)
    }
    @Test fun missingHostPlatformCannotOpenListenerOrApprove() = runTest {
        val h = tailnetHarness(); h.port.state.value = MediaPlatformState(clientAvailable = true)
        val inbox = TailnetApprovalStore(h.engine, h.links, this, { h.now })
        inbox.updateTailscale(tsTunnel()); inbox.listen(); runCurrent()
        assertFalse(inbox.state.value.listening); assertFalse(h.engine.calls.any { it.second.text("op") == "listen" })
    }
}
