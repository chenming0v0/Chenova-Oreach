// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class TailnetMediaConnectionTest {
    @Test fun tailnetWithoutDirectUdpStillRequiresConsentAndStartsOnlyAfterApproval() = runTest {
        val h = tailnetHarness()
        h.engine.info = parseObject(CONTROL_INFO).tsEdit("capabilities" to parseObject(
            """{"direct_udp":false,"tailscale":true,"route_selection":true,"device_connect":true}"""
        )).toString()
        h.links.reload(); runCurrent()
        assertFalse(h.links.state.value.info!!.capabilities.getValue("direct_udp"))
        assertTrue(h.links.state.value.canStart)
        h.links.connectTarget(TS_PEER, SessionPurpose.RemoteControl, false, TS_ROUTE); runCurrent()
        assertFalse(h.engine.calls.any { it.first == "connect" })
        h.connect(); runCurrent()
        val request = h.engine.calls.single { it.first == "connect" }.second
        assertEquals(TS_ROUTE, request.text("route_id"))
        assertEquals(TS_PEER, request.text("target_device_id"))
        assertTrue(request.flag("user_confirmed"))
        assertEquals(SessionPurpose.RemoteControl.wire, request.text("requested_grant"))
        assertTrue(h.port.starts.isEmpty())
        h.engine.sessions[TS_SESSION] = tsView("active", revision = 2u)
        h.links.reload(); runCurrent()
        assertEquals(1, h.port.starts.size)
        h.links.disconnect(); runCurrent()
        assertFalse(h.media.state.value.retainsResources)
    }

    @Test fun transportReadinessKeepsTheOriginalIdleBusyAndDeviceChoiceGates() {
        val info = EngineInfo("test", "ornova/0.2", "local", "key", mapOf("direct_udp" to false, "tailscale" to true))
        val ready = ConnectionState(info = info, phase = LinkPhase.Idle)
        assertTrue(ready.canStart)
        assertTrue(ready.copy(info = info.copy(capabilities = mapOf("direct_udp" to true))).canStart)
        assertFalse(ready.copy(info = info.copy(capabilities = emptyMap())).canStart)
        assertFalse(ready.copy(info = null).canStart)
        assertFalse(ready.copy(busy = true).canStart)
        assertFalse(ready.copy(routesBusy = true).canStart)
        assertFalse(ready.copy(deviceChoices = listOf(SavedDevice("peer", "伙伴"))).canStart)
        LinkPhase.entries.filter { it != LinkPhase.Idle }.forEach { assertFalse(ready.copy(phase = it).canStart) }
    }

    @Test fun realRoutesRequireExplicitConsentAndNeverSendQuicIdentity() = runTest {
        val h = tailnetHarness()
        val routeRequest = h.engine.calls.single { it.first == "routes" }.second
        assertEquals("media_session", routeRequest.text("requested_grant"))
        assertEquals("tcp", routeRequest.text("tailscale_network")); assertEquals(46980L, routeRequest.integer("tailscale_port"))
        h.links.connectTarget(TS_PEER, SessionPurpose.RemoteControl); runCurrent()
        assertFalse(h.engine.calls.any { it.first == "connect" })
        h.connect(); runCurrent()
        val request = h.engine.calls.single { it.first == "connect" }.second
        assertTrue(request.flag("user_confirmed")); assertEquals(TS_ROUTE, request.text("route_id"))
        assertFalse("profile_id" in request); assertFalse("expected_peer_public_key" in request)
        assertEquals(LinkPhase.Connecting, h.links.state.value.phase); assertTrue(h.port.starts.isEmpty())
    }
    @Test fun getRatherThanLegacyIdleStatusAdvancesPendingAndStartsOnceAcrossRenewal() = runTest {
        val h = tailnetHarness(); h.connect(); runCurrent()
        h.engine.sessions[TS_SESSION] = tsView(); h.links.reload(); runCurrent()
        assertEquals("真实Tailnet电脑", h.links.state.value.tailnetSession?.peerName)
        assertTrue(h.port.starts.isEmpty())
        h.engine.sessions[TS_SESSION] = tsView("active", revision = 2u); h.links.reload(); runCurrent()
        assertEquals(LinkPhase.MediaAuthorized, h.links.state.value.phase); assertEquals(1, h.port.starts.size)
        assertEquals(MediaPhase.WaitingForFrame, h.media.state.value.phase); assertFalse(h.media.state.value.firstFrame)
        h.engine.sessions[TS_SESSION] = tsView("active", expiry = 1100, revision = 2u); h.links.reload(); runCurrent()
        assertEquals(1, h.port.starts.size); assertNull(h.links.state.value.notice)
        assertEquals(1, h.engine.calls.count { it.first == "status" })
        assertTrue(h.engine.calls.any { it.first == "tailnet_media" && it.second.text("op") == "get" })
    }
    @Test fun thirtySecondRouteExpiryAndReplacedConfirmationPreventConnect() = runTest {
        val h = tailnetHarness(); h.links.selectRoute(TS_ROUTE); h.now = 1_030_001
        h.connect(); runCurrent(); assertEquals("route_expired", h.links.state.value.notice?.code)
        assertFalse(h.engine.calls.any { it.first == "connect" })
        h.now = 1_000_000; h.engine.nextRoute = "new-route"; h.discover(); runCurrent()
        assertNull(h.links.state.value.routes.effective(TS_PEER, h.now))
        h.links.selectRoute("new-route"); h.connect(); runCurrent()
        assertFalse(h.engine.calls.any { it.first == "connect" })
        h.links.connectTarget(TS_PEER, SessionPurpose.RemoteControl, true, "new-route"); runCurrent()
        assertEquals("new-route", h.engine.calls.single { it.first == "connect" }.second.text("route_id"))
    }
    @Test fun consumedRouteRequiresFreshDiscoveryAndNewConfirmation() = runTest {
        val h = tailnetHarness(); h.connect(); runCurrent(); h.links.disconnect(); runCurrent()
        h.connect(); runCurrent(); assertEquals(1, h.engine.calls.count { it.first == "connect" })
        h.engine.nextRoute = "fresh-route"; h.engine.nextSession = "fedcba9876543210fedcba9876543210"
        h.discover(); runCurrent(); h.links.selectRoute("fresh-route")
        h.links.connectTarget(TS_PEER, SessionPurpose.RemoteControl, false, "fresh-route"); runCurrent()
        assertEquals(1, h.engine.calls.count { it.first == "connect" })
        h.links.connectTarget(TS_PEER, SessionPurpose.RemoteControl, true, "fresh-route"); runCurrent()
        assertEquals(2, h.engine.calls.count { it.first == "connect" })
    }
    @Test fun pendingCancelUsesExactSessionAndCannotStartMedia() = runTest {
        val h = tailnetHarness(); h.connect(); runCurrent(); h.links.disconnect(); runCurrent()
        assertEquals(LinkPhase.Idle, h.links.state.value.phase); assertTrue(h.port.starts.isEmpty())
        assertEquals(TS_SESSION, h.engine.calls.single { it.first == "tailnet_media" && it.second.text("op") == "cancel" }.second.text("session_id"))
        assertFalse(h.engine.calls.any { it.first == "control_plane" || it.first == "disconnect" })
    }
    @Test fun unknownSessionConnectIsInterruptedBeforeWaitingForReply() = runTest {
        val h = tailnetHarness(); h.engine.connectWait = CompletableDeferred()
        h.connect(); runCurrent(); h.links.disconnect(); runCurrent()
        assertEquals(LinkPhase.Idle, h.links.state.value.phase); assertTrue(h.port.starts.isEmpty())
        assertTrue(h.engine.calls.count { it.first == "disconnect" } >= 2)
    }
    @Test fun lateAuthorizedGetCannotReviveCancelledAttempt() = runTest {
        val h = tailnetHarness(); h.connect(); runCurrent()
        h.engine.sessions[TS_SESSION] = tsView("active", revision = 2u)
        h.engine.getWait = CompletableDeferred(); h.links.reload(); runCurrent()
        h.links.disconnect(); runCurrent(); h.engine.getWait!!.complete(Unit); runCurrent()
        assertEquals(LinkPhase.Idle, h.links.state.value.phase); assertTrue(h.port.starts.isEmpty())
    }
    @Test fun oldSessionReplyDoesNotBindToNewRoute() = runTest {
        val h = tailnetHarness(); h.connect(); runCurrent(); h.links.disconnect(); runCurrent()
        h.engine.nextRoute = "fresh-route"; h.engine.nextSession = "fedcba9876543210fedcba9876543210"
        h.discover(); runCurrent(); h.links.selectRoute("fresh-route")
        h.links.connectTarget(TS_PEER, SessionPurpose.RemoteControl, true, "fresh-route"); runCurrent()
        h.engine.getReply = tsView("active"); h.links.reload(); runCurrent()
        assertEquals("source_mismatch", h.links.state.value.notice?.code); assertTrue(h.port.starts.isEmpty())
        assertEquals(h.engine.nextSession, h.engine.calls.last { it.second.text("op") == "cancel" }.second.text("session_id"))
    }
    @Test fun everyTerminalStateIsVisibleAndStopsApprovedOwner() = runTest {
        for (terminal in listOf("rejected", "cancelled", "expired", "closed")) {
            val h = tailnetHarness(); h.connect(); runCurrent()
            h.engine.sessions[TS_SESSION] = tsView("active", revision = 2u); h.links.reload(); runCurrent()
            h.engine.sessions[TS_SESSION] = tsView(terminal, revision = 3u); h.links.reload(); runCurrent()
            assertEquals(terminal, h.links.state.value.tailnetSession?.state)
            assertFalse(h.media.state.value.retainsResources); assertEquals(1, h.port.releases)
            assertFalse(h.media.state.value.firstFrame)
        }
    }
    @Test fun unrelatedAccountLogoutDoesNotStopTailnetButTsLogoutDoes() = runTest {
        val h = tailnetHarness(); h.connect(); runCurrent()
        h.engine.sessions[TS_SESSION] = tsView("active", revision = 2u); h.links.reload(); runCurrent()
        h.media.updateAccount(AccountState(loaded = true)); runCurrent()
        assertTrue(h.media.state.value.retainsResources); assertEquals(0, h.port.interrupts)
        h.links.updateRoutes(AccountState(loaded = true), tsTunnel().copy(loggedIn = false)); runCurrent()
        assertFalse(h.media.state.value.retainsResources); assertEquals(1, h.port.releases)
    }
    @Test fun cancelBusyReleasesLocalMediaAndRetainsAuthorizationForAutomaticRetry() = runTest {
        val h = tailnetHarness(); h.connect(); runCurrent()
        backgroundScope.launch { h.media.observe() }
        h.engine.sessions[TS_SESSION] = tsView("active", revision = 2u); h.links.reload(); runCurrent()
        h.engine.cancelBusy = true; h.media.stop(); runCurrent()
        assertTrue(h.media.state.value.retainsResources); assertEquals(1, h.port.releases)
        assertEquals("closed", h.engine.snapshotPhase)
        assertEquals("busy", h.media.state.value.notice?.code)
        h.engine.cancelBusy = false
        advanceTimeBy(1_000); runCurrent()
        assertFalse(h.media.state.value.retainsResources); assertEquals(2, h.port.releases)
        assertTrue(readTailnetMediaSession(h.engine.sessions.getValue(TS_SESSION)).terminal)
    }
    @Test fun wrongInitialPeerAndRoleNeverReachPlatform() = runTest {
        for ((key, value) in listOf("peer_id" to TS_PEER + "-other", "role" to "host")) {
            val h = tailnetHarness(); h.engine.connectReply = tsView("active").tsEdit(key to JsonPrimitive(value))
            h.connect(); runCurrent(); assertTrue(h.port.starts.isEmpty()); assertEquals(LinkPhase.Failed, h.links.state.value.phase)
        }
    }
    @Test fun failedPendingCancellationRevokesLocalConsentBeforeLateApproval() = runTest {
        val h = tailnetHarness(); h.connect(); runCurrent()
        h.engine.cancelBusy = true; h.links.disconnect(); runCurrent()
        assertEquals(LinkPhase.Failed, h.links.state.value.phase)
        h.engine.sessions[TS_SESSION] = tsView("active", revision = 2u); h.links.reload(); runCurrent()
        assertTrue(h.port.starts.isEmpty()); assertEquals("cancelled", h.links.state.value.notice?.code)
        h.engine.cancelBusy = false; h.links.disconnect(); runCurrent()
        assertEquals(LinkPhase.Idle, h.links.state.value.phase)
    }

    @Test fun failedGetRevokesSessionAndReleasesExistingMediaOwner() = runTest {
        val h = tailnetHarness(); h.connect(); runCurrent()
        h.engine.sessions[TS_SESSION] = tsView("active", revision = 2u); h.links.reload(); runCurrent()
        h.engine.getFailure = "not_found"; h.links.reload(); runCurrent()
        assertEquals(LinkPhase.Failed, h.links.state.value.phase); assertEquals("not_found", h.links.state.value.notice?.code)
        assertFalse(h.media.state.value.retainsResources); assertEquals(1, h.port.releases)
        assertTrue(h.engine.calls.any { it.second.text("op") == "cancel" })
    }

}
