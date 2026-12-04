// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PeerTrustTest {
    @Test fun firstAuthenticatedConnectionDoesNotRememberWithoutConsent() = runTest {
        val engine = PeerTestEngine()
        val secrets = UiTestSecrets()
        val store = trustConnection(engine, secrets)
        store.reload(); runCurrent()
        store.connect(PEER_INVITE); runCurrent()
        assertEquals(LinkPhase.Connected, store.state.value.phase)
        assertEquals(PEER_KEY_A, store.state.value.authenticatedPeer?.publicKey)
        assertFalse(store.state.value.authenticatedPeer!!.remembered)
        assertEquals(setOf("invite"), engine.payload("connect").keys)
        assertTrue(secrets.values.isEmpty())
    }

    @Test fun explicitRememberSurvivesStoreRecreationAndPinsActualConnectAndListen() = runTest {
        val engine = PeerTestEngine()
        val secrets = UiTestSecrets()
        secrets.write("identity-pkcs8", "existing-private-identity")
        val device = SavedDevice("peer", "家里电脑", "server-a")
        val first = trustConnection(engine, secrets)
        first.reload(); runCurrent(); first.selectDevice(device)
        first.connect(PEER_INVITE); runCurrent(); first.rememberPeer(); runCurrent()
        assertTrue(first.state.value.authenticatedPeer!!.remembered)
        first.disconnect(); runCurrent()
        val restored = trustConnection(engine, secrets)
        restored.reload(); runCurrent(); restored.selectDevice(device)
        restored.connect(PEER_INVITE); runCurrent()
        assertEquals(PEER_KEY_A, engine.payload("connect").text("expected_peer_public_key"))
        assertEquals(setOf("invite", "expected_peer_public_key"), engine.payload("connect").keys)
        restored.disconnect(); runCurrent(); restored.listen(""); runCurrent()
        assertEquals(PEER_KEY_A, engine.payload("listen").text("expected_peer_public_key"))
        assertEquals(setOf("bind_addr", "expected_peer_public_key"), engine.payload("listen").keys)
        assertEquals("existing-private-identity", secrets.read("identity-pkcs8"))
    }

    @Test fun changedInviteDeviceIdCannotEscapeSelectedRecordPin() = runTest {
        val engine = PeerTestEngine()
        val secrets = UiTestSecrets()
        val store = trustConnection(engine, secrets)
        store.reload(); runCurrent(); store.selectDevice(SavedDevice("peer", "设备", "p"))
        store.connect(PEER_INVITE); runCurrent(); store.rememberPeer(); runCurrent()
        val original = secrets.values.toMap()
        store.disconnect(); runCurrent()
        engine.connectReply = peerReply("attacker-new-device", PEER_KEY_B)
        store.connect("ornova://invite/v1#different-device-id", "attacker-new-device"); runCurrent()
        assertEquals(PEER_KEY_A, engine.payload("connect").text("expected_peer_public_key"))
        assertEquals("identity_changed", store.state.value.notice?.code)
        assertEquals("disconnect", engine.calls.last().first)
        assertNull(store.state.value.authenticatedPeer)
        store.rememberPeer(); runCurrent()
        assertEquals(original, secrets.values)
    }

    @Test fun profilesAndManualNamespaceNeverReuseEachOthersPin() = runTest {
        val engine = PeerTestEngine()
        val secrets = UiTestSecrets()
        val store = trustConnection(engine, secrets)
        val a = SavedDevice("peer", "同名设备", "a")
        val b = a.copy(profileId = "b")
        store.reload(); runCurrent(); store.selectDevice(a)
        store.connect(PEER_INVITE); runCurrent(); store.rememberPeer(); runCurrent()
        store.disconnect(); runCurrent(); store.selectDevice(b)
        engine.connectReply = peerReply(key = PEER_KEY_B)
        store.connect(PEER_INVITE); runCurrent()
        assertNull(engine.payload("connect").text("expected_peer_public_key"))
        store.rememberPeer(); runCurrent(); store.disconnect(); runCurrent()
        store.selectDevice(a.copy(profileId = null)); store.connect(PEER_INVITE); runCurrent()
        assertNull(engine.payload("connect").text("expected_peer_public_key"))
        store.disconnect(); runCurrent(); store.selectDevice(a)
        engine.connectReply = peerReply()
        store.connect(PEER_INVITE); runCurrent()
        assertEquals(PEER_KEY_A, engine.payload("connect").text("expected_peer_public_key"))
        store.disconnect(); runCurrent(); store.selectDevice(b)
        engine.connectReply = peerReply(key = PEER_KEY_B)
        store.connect(PEER_INVITE); runCurrent()
        assertEquals(PEER_KEY_B, engine.payload("connect").text("expected_peer_public_key"))
        assertEquals(2, secrets.values.size)
    }

    @Test fun incomingAuthenticatedIdentityCanBeRememberedAndMismatchesAreRejected() = runTest {
        val engine = PeerTestEngine()
        val secrets = UiTestSecrets()
        val store = trustConnection(engine, secrets)
        val device = SavedDevice("peer", "伙伴", "p")
        store.reload(); runCurrent(); store.selectDevice(device)
        store.listen(""); runCurrent()
        engine.status = peerReply()
        store.reload(); runCurrent()
        assertEquals(device, store.state.value.authenticatedPeer?.device)
        assertTrue(secrets.values.isEmpty())
        store.rememberPeer(); runCurrent(); store.disconnect(); runCurrent()
        store.listen(""); runCurrent()
        assertEquals(PEER_KEY_A, engine.payload("listen").text("expected_peer_public_key"))
        engine.status = peerReply(key = PEER_KEY_B)
        store.reload(); runCurrent()
        assertEquals(LinkPhase.Failed, store.state.value.phase)
        assertEquals("identity_changed", store.state.value.notice?.code)
        assertEquals(device, store.state.value.pairingConflict?.device)
        assertEquals(listOf(PEER_KEY_A), secrets.values.values.toList())
    }

    @Test fun selectedHistoryPreservesProfileAndDifferentSameIdRecordsRequireSelection() = runTest {
        val secrets = UiTestSecrets()
        val library = DeviceLibrary(secrets, this, StandardTestDispatcher(testScheduler))
        val a = SavedDevice("peer", "电脑", "a", favorite = true)
        val b = a.copy(profileId = "b")
        library.connected(a, 100); runCurrent()
        library.connected(b, 200); runCurrent()
        val restored = DeviceLibrary(secrets, this, StandardTestDispatcher(testScheduler))
        restored.load(); runCurrent()
        assertEquals(setOf("a", "b"), restored.state.value.devices.map { it.profileId }.toSet())
        assertTrue(restored.state.value.devices.all { it.favorite })
        val store = trustConnection(PeerTestEngine(), secrets)
        store.reload(); runCurrent()
        store.selectDeviceId("peer", restored.state.value.devices)
        assertFalse(store.state.value.canStart)
        assertEquals(2, store.state.value.deviceChoices.size)
        store.selectDevice(restored.state.value.devices.first { it.profileId == "a" })
        assertEquals("a", store.state.value.selectedDevice?.profileId)
        assertTrue(store.state.value.canStart)
    }

    @Test fun invitationLimitMatchesTwentyFourKiBWireContract() = runTest {
        val engine = PeerTestEngine()
        val store = trustConnection(engine, UiTestSecrets())
        store.reload(); runCurrent()
        val invite = "ornova://invite/v1#".padEnd(24 * 1024, 'a')
        store.connect(invite); runCurrent()
        assertEquals(invite, engine.payload("connect").text("invite"))
        store.disconnect(); runCurrent()
        val count = engine.calls.count { it.first == "connect" }
        store.connect(invite + "a"); runCurrent()
        assertEquals("invalid_input", store.state.value.notice?.code)
        assertEquals(count, engine.calls.count { it.first == "connect" })
        store.connect(""); runCurrent()
        assertEquals(count, engine.calls.count { it.first == "connect" })
    }
}
