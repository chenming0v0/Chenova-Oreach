// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PeerTrustFailureTest {
    @Test fun repairNeedsConfirmationAndFreshAuthenticationBeforeExplicitReplacement() = runTest {
        val engine = PeerTestEngine()
        val secrets = UiTestSecrets()
        val store = trustConnection(engine, secrets)
        val device = SavedDevice("peer", "设备", "p")
        store.reload(); runCurrent(); store.selectDevice(device)
        store.connect(PEER_INVITE); runCurrent(); store.rememberPeer(); runCurrent()
        val old = secrets.values.toMap()
        store.disconnect(); runCurrent()
        engine.connectFailure = "identity_changed"
        store.connect(PEER_INVITE); runCurrent()
        assertEquals(device, store.state.value.pairingConflict?.device)
        store.confirmRepair(); runCurrent()
        assertFalse(store.state.value.repairAuthorized)
        store.requestRepair(); store.cancelRepair(); store.confirmRepair(); runCurrent()
        assertFalse(store.state.value.repairAuthorized)
        store.requestRepair(); store.confirmRepair(); runCurrent()
        assertTrue(store.state.value.repairAuthorized)
        assertEquals(old, secrets.values)
        engine.connectFailure = null
        engine.connectReply = peerReply("new-peer", PEER_KEY_B)
        store.connect(PEER_INVITE); runCurrent()
        assertNull(engine.payload("connect").text("expected_peer_public_key"))
        assertEquals(PEER_KEY_B, store.state.value.authenticatedPeer?.publicKey)
        assertEquals(old, secrets.values)
        store.rememberPeer(); runCurrent()
        assertEquals(listOf(PEER_KEY_B), secrets.values.values.toList())
        store.disconnect(); runCurrent(); store.connect(PEER_INVITE); runCurrent()
        assertEquals(PEER_KEY_B, engine.payload("connect").text("expected_peer_public_key"))
        assertEquals(LinkPhase.Connected, store.state.value.phase)
    }

    @Test fun failedOrCancelledRepairKeepsOldTrustAndOrdinaryRetryStillPins() = runTest {
        val engine = PeerTestEngine()
        val secrets = UiTestSecrets()
        val store = trustConnection(engine, secrets)
        store.reload(); runCurrent(); store.selectDevice(SavedDevice("peer", "设备"))
        store.connect(PEER_INVITE); runCurrent(); store.rememberPeer(); runCurrent()
        val old = secrets.values.toMap()
        store.disconnect(); runCurrent()
        engine.connectFailure = "identity_changed"
        store.connect(PEER_INVITE); runCurrent()
        store.requestRepair(); store.confirmRepair(); runCurrent()
        engine.connectFailure = "timeout"
        store.connect(PEER_INVITE); runCurrent()
        assertNull(engine.payload("connect").text("expected_peer_public_key"))
        store.rememberPeer(); runCurrent()
        assertEquals(old, secrets.values)
        store.disconnect(); runCurrent()
        store.connect(PEER_INVITE); runCurrent()
        assertEquals(PEER_KEY_A, engine.payload("connect").text("expected_peer_public_key"))
        store.requestRepair(); store.confirmRepair(); runCurrent()
        store.disconnect(); runCurrent()
        store.connect(PEER_INVITE); runCurrent()
        assertEquals(PEER_KEY_A, engine.payload("connect").text("expected_peer_public_key"))
        assertEquals(old, secrets.values)
    }

    @Test fun lateCancelledHandshakeCannotPublishOrPersistTrust() = runTest {
        val release = CompletableDeferred<Unit>()
        val engine = PeerTestEngine()
        val secrets = UiTestSecrets()
        val store = trustConnection(engine, secrets)
        store.reload(); runCurrent()
        engine.connectAction = { withContext(NonCancellable) { release.await(); peerReply() } }
        store.connect(PEER_INVITE); runCurrent()
        store.disconnect(); runCurrent()
        release.complete(Unit); runCurrent()
        store.rememberPeer(); runCurrent()
        assertEquals(LinkPhase.Idle, store.state.value.phase)
        assertNull(store.state.value.authenticatedPeer)
        assertEquals("disconnect", engine.calls.last().first)
        assertTrue(secrets.values.isEmpty())
    }

    @Test fun cancellingQueuedRememberDoesNotWrite() = runTest {
        val engine = PeerTestEngine()
        val secrets = UiTestSecrets()
        val store = trustConnection(engine, secrets)
        store.reload(); runCurrent(); store.connect(PEER_INVITE); runCurrent()
        store.rememberPeer()
        store.disconnect(); runCurrent()
        assertEquals(LinkPhase.Idle, store.state.value.phase)
        assertTrue(secrets.values.isEmpty())
    }

    @Test fun incompleteOrOldProtocolResponsesAreClosedAndCannotBeRemembered() = runTest {
        val valid = parseObject(peerReply())
        val invalid = listOf(
            JsonObject(valid - "peer_public_key").toString(),
            JsonObject(valid - "protocol").toString(),
            JsonObject(valid - "session_id").toString(),
            peerReply().replace("ornova/0.2", "ornova/0.1"),
            peerReply().replace("quic-v1", "ornova-udp"),
            peerReply(key = "not-a-public-key"),
            peerReply(key = "A".repeat(42) + "B"),
            peerReply(key = PEER_KEY_A + "="),
        )
        for (reply in invalid) {
            val engine = PeerTestEngine().apply { connectReply = reply }
            val secrets = UiTestSecrets()
            val store = trustConnection(engine, secrets)
            store.reload(); runCurrent(); store.connect(PEER_INVITE); runCurrent()
            assertEquals("invalid_response", store.state.value.notice?.code)
            assertEquals("disconnect", engine.calls.last().first)
            assertNull(store.state.value.authenticatedPeer)
            store.rememberPeer(); runCurrent()
            assertTrue(secrets.values.isEmpty())
        }
    }

    @Test fun pollingNewlyRememberedSessionKeepsPinAndRejectsChangedIdentity() = runTest {
        val engine = PeerTestEngine()
        val secrets = UiTestSecrets()
        val store = trustConnection(engine, secrets)
        store.reload(); runCurrent(); store.connect(PEER_INVITE); runCurrent()
        store.rememberPeer(); runCurrent(); store.reload(); runCurrent()
        assertTrue(store.state.value.authenticatedPeer!!.remembered)
        engine.status = peerReply(key = PEER_KEY_B)
        store.reload(); runCurrent()
        assertEquals("identity_changed", store.state.value.notice?.code)
        assertEquals(PEER_KEY_A, store.state.value.pairingConflict?.publicKey)
        assertEquals(listOf(PEER_KEY_A), secrets.values.values.toList())
    }

    @Test fun pageRecreationKeepsApplicationSessionAndOriginalProfileContext() = runTest {
        val engine = PeerTestEngine()
        val secrets = UiTestSecrets()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val page = CoroutineScope(Job() + dispatcher)
        val original = ConnectionStore(engine, page, secrets, dispatcher)
        val device = SavedDevice("peer", "家里电脑", "original-profile")
        original.reload(); runCurrent(); original.selectDevice(device)
        original.listen(""); runCurrent()
        page.cancel()
        engine.status = peerReply()
        val restored = trustConnection(engine, secrets)
        restored.reload(); runCurrent()
        assertEquals(LinkPhase.Connected, restored.state.value.phase)
        assertEquals(device, restored.state.value.authenticatedPeer?.device)
        assertFalse(engine.calls.any { it.first == "disconnect" })
        restored.rememberPeer(); runCurrent()
        assertEquals(PEER_KEY_A, secrets.read("peer-trust-v1:${device.trustKey}"))
        assertNull(secrets.read("peer-trust-v1:${device.copy(profileId = null).trustKey}"))
        restored.disconnect(); runCurrent()
    }

    @Test fun malformedStoredTrustFailsClosedBeforeDialing() = runTest {
        val engine = PeerTestEngine()
        val secrets = UiTestSecrets()
        val store = trustConnection(engine, secrets)
        val device = SavedDevice("peer", "设备", "p")
        secrets.write("peer-trust-v1:${device.trustKey}", "damaged-key")
        store.reload(); runCurrent(); store.selectDevice(device)
        store.connect(PEER_INVITE); runCurrent()
        assertEquals("invalid_response", store.state.value.notice?.code)
        assertFalse(engine.calls.any { it.first == "connect" })
        assertEquals("damaged-key", secrets.read("peer-trust-v1:${device.trustKey}"))
    }

    @Test fun unverifiedIncomingStatusCannotOfferAnIdentityToRemember() = runTest {
        val engine = PeerTestEngine()
        val secrets = UiTestSecrets()
        val store = trustConnection(engine, secrets)
        store.reload(); runCurrent(); store.listen(""); runCurrent()
        engine.status = JsonObject(parseObject(peerReply()) - "peer_public_key").toString()
        store.reload(); runCurrent()
        assertEquals("invalid_response", store.state.value.notice?.code)
        assertNull(store.state.value.authenticatedPeer)
        assertEquals("disconnect", engine.calls.last().first)
        store.rememberPeer(); runCurrent()
        assertTrue(secrets.values.isEmpty())
    }

    @Test fun changingNextTargetDoesNotRebindAuthenticatedSessionOrStoredTrust() = runTest {
        val engine = PeerTestEngine()
        val secrets = UiTestSecrets()
        val store = trustConnection(engine, secrets)
        val first = SavedDevice("peer", "原设备", "a")
        val next = first.copy(profileId = "b")
        store.reload(); runCurrent(); store.selectDevice(first)
        store.listen(""); runCurrent(); store.selectDevice(next)
        engine.status = peerReply()
        store.reload(); runCurrent(); store.rememberPeer(); runCurrent()
        assertEquals(first, store.state.value.authenticatedPeer?.device)
        assertEquals(next, store.state.value.selectedDevice)
        store.disconnect(); runCurrent(); store.connect(PEER_INVITE); runCurrent()
        assertNull(engine.payload("connect").text("expected_peer_public_key"))
    }
}
