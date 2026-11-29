// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.*
import kotlin.test.*

class TailnetMediaDtoTest {
    @Test fun initialConnectingAndEarlyFailureUseRealSparseDto() {
        val initial = tsView("connecting")
        val pending = readTailnetMediaSession(initial)
        assertNull(pending.identity); assertNull(pending.generation)
        assertFailsWith<InputFailure> { pending.authorization() }
        val failed = readTailnetMediaSession(initial.tsEdit("status" to JsonPrimitive("media_terminated"),
            "state" to JsonPrimitive("closed"), "error" to JsonPrimitive("timeout")))
        assertTrue(failed.terminal); assertEquals("timeout", failed.error)
    }
    @Test fun fullAuthorizationUsesStableIdentityAndEmptyLegacyFields() {
        val auth = readTailnetMediaSession(tsView("active")).authorization()
        assertEquals(MediaAuthorizationSource.Tailscale, auth.source)
        assertEquals("", auth.profileId); assertEquals("", auth.peerPublicKey)
        assertEquals(TS_PEER, auth.peerDeviceId); assertEquals("真实Tailnet电脑", auth.tailnet?.peerName)
        assertEquals(7uL, auth.tailnet?.localGeneration)
        assertEquals(MediaAuthorizationSource.ControlPlane, MEDIA_AUTH.source); assertNull(MEDIA_AUTH.tailnet)
    }
    @Test fun forgedFieldsOrWrongProtocolAndGrantCannotAuthorize() {
        for ((field, value) in listOf("profile_id" to "invented", "peer_public_key" to PEER_KEY_A,
            "protocol" to "ornova/0.2", "transport" to "quic-v1", "grant" to "transport_socket", "peer_device_id" to "another")) {
            assertFailsWith<InputFailure> { readTailnetMediaSession(tsView("active").tsEdit(field to JsonPrimitive(value))) }
        }
        assertFailsWith<InputFailure> { readTailnetMediaSession(tsView("active").tsEdit("media_ready" to JsonPrimitive(true))) }
        assertFailsWith<InputFailure> { readTailnetMediaSession(tsView("connecting").tsEdit("status" to JsonPrimitive("media_authorized"), "state" to JsonPrimitive("active"))) }
    }
    @Test fun approvalBindsExactUlongRevisionAndRequiresHostPending() {
        val session = readTailnetMediaSession(tsView(role = "host", revision = ULong.MAX_VALUE))
        assertTrue(session.canDecide(1000)); assertFalse(session.canDecide(1060))
        val request = session.decisionPayload(true)
        assertEquals(ULong.MAX_VALUE.toString(), request.text("expected_revision"))
        assertEquals(setOf("op", "session_id", "expected_revision", "expected_peer_id", "expected_grant", "user_confirmed"), request.keys)
        assertEquals("media_session", request.text("expected_grant")); assertTrue(request.flag("user_confirmed"))
        assertFalse(readTailnetMediaSession(tsView()).canDecide(1000))
    }
    @Test fun activeWithoutInstalledLeaseStaysPendingAndTerminalCannotRevive() {
        val pending = readTailnetMediaSession(tsView("active").tsEdit("status" to JsonPrimitive("media_pending")))
        assertFailsWith<InputFailure> { pending.authorization() }
        val closed = readTailnetMediaSession(tsView("closed", revision = 4u))
        assertFailsWith<InputFailure> { closed.requireSuccessor(readTailnetMediaSession(tsView("active", revision = 5u))) }
    }
    @Test fun changedSessionRouteRoleAndLoginGenerationAreRejected() {
        val original = readTailnetMediaSession(tsView())
        for ((field, value) in listOf("session_id" to JsonPrimitive("different"), "route_id" to JsonPrimitive("different"),
            "role" to JsonPrimitive("host"), "current_node" to JsonPrimitive("new-runtime"), "local_generation" to JsonPrimitive(8),
            "peer_ip" to JsonPrimitive("100.64.0.3"))) {
            assertFailsWith<InputFailure> { original.requireSuccessor(readTailnetMediaSession(tsView("active").tsEdit(field to value))) }
        }
    }
    @Test fun tailnetApprovalCannotDeclareFirstFrame() {
        val auth = readTailnetMediaSession(tsView("active")).authorization()
        val ui = MediaUiState(authorization = auth).acceptOperation(parseObject(MEDIA_ACCEPTED))
            .snapshot(mediaSnapshot("streaming").tsEdit("context" to mediaContext(TS_SESSION)))
        assertEquals(MediaPhase.WaitingForFrame, ui.phase); assertFalse(ui.firstFrame); assertFalse(ui.canControl)
    }
}
