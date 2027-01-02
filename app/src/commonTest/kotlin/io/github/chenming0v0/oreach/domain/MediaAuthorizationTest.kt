// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class MediaAuthorizationTest {
    @Test fun routesAndConnectRequireExplicitMediaConsent() = runTest {
        val engine = MediaTestEngine(); val port = MediaTestPort(); val media = MediaStore(engine, this, port)
        val links = ConnectionStore(engine, this, nowMillis = { 1_000_000 }, media = media)
        links.reload(); runCurrent(); links.updateRoutes(controlAccount())
        links.discoverRoutes(CONTROL_PEER, purpose = SessionPurpose.RemoteControl); runCurrent()
        assertEquals("media_session", engine.calls.last { it.first == "routes" }.second.text("requested_grant"))
        links.connectTarget(CONTROL_PEER, SessionPurpose.RemoteControl); runCurrent()
        assertFalse(engine.calls.any { it.first == "connect" })
        links.connectTarget(CONTROL_PEER, SessionPurpose.RemoteControl, true); runCurrent()
        val request = engine.calls.single { it.first == "connect" }.second
        assertEquals("media_session", request.text("requested_grant")); assertTrue(request.flag("user_confirmed"))
        assertEquals(LinkPhase.MediaAuthorized, links.state.value.phase)
        assertEquals(MediaPhase.WaitingForFrame, media.state.value.phase); assertFalse(media.state.value.firstFrame)
        assertEquals(MediaRole.Client, port.starts.single().role)
    }

    @Test fun localIdentityResolvedAfterDiscoveryBlocksTheSelectedRemoteRoute() = runTest {
        val engine = MediaTestEngine()
        val port = MediaTestPort()
        var local = false
        val links = ConnectionStore(engine, this, nowMillis = { 1_000_000 }, media = MediaStore(engine, this, port),
            isLocalTarget = { local && it.id == CONTROL_PEER })
        val account = controlAccount()
        val registration = account.controls.values.single()
        val selected = SavedDevice(CONTROL_PEER, "旧名称", registration.profileId,
            ownerAccount = registration.accountId, ownerInstance = registration.instanceId)
        links.reload(); runCurrent()
        links.updateRoutes(account)
        links.selectDevice(selected)
        links.discoverRoutes(selected.id, purpose = SessionPurpose.RemoteControl); runCurrent()
        val route = links.state.value.routes.routes.single()
        assertTrue(route.available)
        local = true
        links.connectTarget(selected.id, SessionPurpose.RemoteControl, userConfirmed = true, expectedRouteId = route.id)
        runCurrent()
        assertEquals("self_target", links.state.value.notice?.code)
        assertFalse(engine.calls.any { it.first == "connect" })
        assertTrue(port.starts.isEmpty())
    }

    @Test fun replacingTheServerInstanceInvalidatesCachedRoutesAndEndsExistingSessions() = runTest {
        val account = controlAccount()
        val owner = account.controls.values.single()
        val replacement = account.copy(controls = mapOf(owner.profileId to owner.copy(instanceId = "other-instance")))
        for (alreadyConnected in listOf(false, true)) {
            val engine = MediaTestEngine()
            val media = MediaStore(engine, this, MediaTestPort())
            val links = ConnectionStore(engine, this, nowMillis = { 1_000_000 }, media = media)
            links.reload(); runCurrent()
            links.updateRoutes(account)
            links.discoverRoutes(CONTROL_PEER, purpose = SessionPurpose.RemoteControl); runCurrent()
            assertTrue(links.state.value.routes.routes.single().available)
            if (alreadyConnected) {
                links.connectTarget(CONTROL_PEER, SessionPurpose.RemoteControl, userConfirmed = true); runCurrent()
                assertEquals(LinkPhase.MediaAuthorized, links.state.value.phase)
            }
            links.updateRoutes(replacement); runCurrent()
            if (alreadyConnected) {
                assertTrue(engine.calls.any { it.first == "disconnect" })
                assertEquals(LinkPhase.Idle, links.state.value.phase)
            } else {
                links.connectTarget(CONTROL_PEER, SessionPurpose.RemoteControl, userConfirmed = true); runCurrent()
                assertEquals("source_mismatch", links.state.value.notice?.code)
                assertFalse(engine.calls.any { it.first == "connect" })
            }
            assertFalse(media.state.value.retainsResources)
        }
    }

    @Test fun mediaApprovalBindsActualPeerRevisionAndExpectedGrant() = runTest {
        val engine = MediaTestEngine(); val media = MediaStore(engine, this, MediaTestPort())
        val links = ConnectionStore(engine, this, nowMillis = { 1_000_000 }, media = media)
        links.reload(); runCurrent()
        val sessions = ControlSessionStore(engine, links, this, { 1_000_000 })
        val account = controlAccount(JsonArray(listOf(controlSessionJson(grant = "media_session"))))
        val session = account.controls.values.single().sessions.single()
        sessions.updateAccount(account)
        assertFalse(engine.calls.any { it.second.text("op") == "accept" })
        sessions.approve(session); runCurrent()
        val request = engine.calls.single { it.second.text("op") == "accept" }.second
        assertEquals("media_session", request.text("expected_grant")); assertEquals(PEER_KEY_A, request.text("expected_peer_public_key"))
        assertEquals(1L, request.integer("expected_revision")); assertTrue(request.flag("user_confirmed"))
        engine.status = mediaAuthorized("host"); engine.snapshot = mediaSnapshot("preparing_host", role = "host")
        links.reload(); runCurrent()
        assertEquals(MediaRole.Host, media.state.value.authorization?.role)
        assertEquals(MediaPhase.PreparingHost, media.state.value.phase)
    }

    @Test fun wrongGrantPeerOrRoleNeverStartsPlatform() = runTest {
        for (reply in listOf(mediaAuthorized().replace("\"grant\":\"media_session\"", "\"grant\":\"diagnostic_echo\""),
            mediaAuthorized().replace(CONTROL_PEER, "another-peer"), mediaAuthorized("host"), controlConnected())) {
            val engine = MediaTestEngine(); engine.connected = reply
            val port = MediaTestPort(); val media = MediaStore(engine, this, port)
            val links = ConnectionStore(engine, this, nowMillis = { 1_000_000 }, media = media)
            links.reload(); runCurrent(); links.updateRoutes(controlAccount()); links.discoverRoutes(CONTROL_PEER, purpose = SessionPurpose.RemoteControl); runCurrent()
            links.connectTarget(CONTROL_PEER, SessionPurpose.RemoteControl, true); runCurrent()
            assertEquals(LinkPhase.Failed, links.state.value.phase); assertTrue(port.starts.isEmpty())
            assertTrue(engine.calls.any { it.first == "disconnect" })
        }
    }

    @Test fun approvalReplyCannotChangeGrantedPurposeOrPeer() = runTest {
        val accepted = controlSessionJson("accepted", 2, "media_session").toString()
        for (reply in listOf(accepted.replace("media_session", "diagnostic_echo"), accepted.replace(CONTROL_PEER, "foreign-peer"))) {
            val engine = MediaTestEngine(); engine.acceptReply = reply
            val port = MediaTestPort(); val media = MediaStore(engine, this, port)
            val links = ConnectionStore(engine, this, nowMillis = { 1_000_000 }, media = media)
            links.reload(); runCurrent()
            val sessions = ControlSessionStore(engine, links, this, { 1_000_000 })
            val account = controlAccount(JsonArray(listOf(controlSessionJson(grant = "media_session"))))
            sessions.updateAccount(account); sessions.approve(account.controls.values.single().sessions.single()); runCurrent()
            assertEquals("invalid_response", links.state.value.notice?.code)
            assertTrue(port.starts.isEmpty()); assertEquals("disconnect", engine.calls.last().first)
        }
    }

    @Test fun unexpectedAuthorizedStatusWithoutLocalConsentIsRejected() = runTest {
        val engine = MediaTestEngine(); engine.status = mediaAuthorized()
        val port = MediaTestPort(); val links = ConnectionStore(engine, this, nowMillis = { 1_000_000 }, media = MediaStore(engine, this, port))
        links.reload(); runCurrent()
        assertEquals("authorization_denied", links.state.value.notice?.code); assertTrue(port.starts.isEmpty())
    }

    @Test fun pendingConnectCancellationInterruptsBeforeJoining() = runTest {
        val engine = MediaTestEngine(); engine.connectWait = CompletableDeferred()
        val port = MediaTestPort(); val links = ConnectionStore(engine, this, nowMillis = { 1_000_000 }, media = MediaStore(engine, this, port))
        links.reload(); runCurrent(); links.updateRoutes(controlAccount()); links.discoverRoutes(CONTROL_PEER, purpose = SessionPurpose.RemoteControl); runCurrent()
        links.connectTarget(CONTROL_PEER, SessionPurpose.RemoteControl, true); runCurrent()
        links.disconnect(); runCurrent()
        assertEquals(LinkPhase.Idle, links.state.value.phase); assertTrue(port.starts.isEmpty())
        assertTrue(engine.calls.count { it.first == "disconnect" } >= 2)
    }

    @Test fun changedConfirmedRouteDoesNotSendConnect() = runTest {
        val engine = MediaTestEngine(); val links = ConnectionStore(engine, this, nowMillis = { 1_000_000 }, media = MediaStore(engine, this, MediaTestPort()))
        links.reload(); runCurrent(); links.updateRoutes(controlAccount()); links.discoverRoutes(CONTROL_PEER, purpose = SessionPurpose.RemoteControl); runCurrent()
        links.connectTarget(CONTROL_PEER, SessionPurpose.RemoteControl, true, expectedRouteId = "previous-route")
        runCurrent(); assertFalse(engine.calls.any { it.first == "connect" })
    }

    @Test fun tailnetSocketCannotBePromotedToMedia() {
        val raw = realRouteJson(source = "tailscale").replace("diagnostic_echo", "transport_socket")
        assertFailsWith<InputFailure> { readRoutes(parseObject(raw), CONTROL_PEER, listOf(CONTROL_PROFILE), true, SessionPurpose.RemoteControl) }
    }
}
