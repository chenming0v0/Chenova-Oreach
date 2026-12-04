// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ControlApprovalTest {
    private class Engine : EnginePort {
        val calls = mutableListOf<Pair<String, JsonObject>>()
        var status = """{"status":"idle"}"""
        override suspend fun request(operation: String, payload: String): String {
            val request = parseObject(payload); calls += operation to request
            return when (operation) {
                "info" -> CONTROL_INFO
                "status" -> status
                "disconnect" -> """{"status":"idle"}""".also { status = it }
                "control_plane" -> when (request.text("op")) {
                    "accept" -> controlSessionJson("accepted", 2).toString()
                    "reject" -> controlSessionJson("rejected", 2).toString()
                    "close" -> controlSessionJson("closed", 2).toString()
                    else -> error("unsupported")
                }
                else -> error("unsupported")
            }
        }
        override fun shutdown() = Unit
    }

    @Test fun confirmationBindsProfileRevisionPeerAndDiagnosticPermission() = runTest {
        val engine = Engine(); val secrets = UiTestSecrets(); val dispatcher = StandardTestDispatcher(testScheduler)
        val connections = ConnectionStore(engine, this, secrets, dispatcher, { 1_000_000 })
        connections.reload(); runCurrent()
        val store = ControlSessionStore(engine, connections, this, { 1_000_000 })
        val account = controlAccount(JsonArray(listOf(controlSessionJson())))
        val session = account.controls.values.single().sessions.single()
        store.updateAccount(account); connections.updateRoutes(account)
        store.requestApproval(session); runCurrent()
        assertFalse(engine.calls.any { it.second.text("op") == "accept" })
        store.confirmApproval(); runCurrent()
        val request = engine.calls.single { it.second.text("op") == "accept" }.second
        assertEquals("home", request.text("profile_id")); assertEquals(CONTROL_SESSION, request.text("session_id"))
        assertEquals(1L, request.integer("expected_revision")); assertTrue(request.flag("user_confirmed"))
        assertEquals(PEER_KEY_A, request.text("expected_peer_public_key"))
        assertTrue(Regex("[0-9a-f]{32}").matches(request.requiredText("idempotency_key")))
        assertEquals(LinkPhase.Connecting, connections.state.value.phase)
        engine.status = controlConnected(); connections.reload(); runCurrent()
        assertEquals(LinkPhase.Connected, connections.state.value.phase)
        connections.rememberPeer(); runCurrent()
        assertEquals(PEER_KEY_A, PeerTrustStore(secrets, dispatcher).read(SavedDevice(CONTROL_PEER, "伙伴", "home")))
    }

    @Test fun acceptedRequestCannotAuthenticateAnotherSessionOrProfile() = runTest {
        for (wrong in listOf(controlConnected().replace(CONTROL_SESSION, "66".repeat(16)), controlConnected().replace("home", "other"))) {
            val engine = Engine(); val dispatcher = StandardTestDispatcher(testScheduler)
            val connections = ConnectionStore(engine, this, UiTestSecrets(), dispatcher, { 1_000_000 })
            connections.reload(); runCurrent()
            val store = ControlSessionStore(engine, connections, this, { 1_000_000 })
            val account = controlAccount(JsonArray(listOf(controlSessionJson())))
            store.updateAccount(account); store.requestApproval(account.controls.values.single().sessions.single())
            store.confirmApproval(); runCurrent(); engine.status = wrong
            connections.reload(); runCurrent()
            assertEquals("source_mismatch", connections.state.value.notice?.code)
            assertNull(connections.state.value.authenticatedPeer)
            assertEquals("disconnect", engine.calls.last().first)
        }
    }

    @Test fun changedRevisionOrLoggedOutProfileInvalidatesOpenConfirmation() = runTest {
        val engine = Engine(); val connections = ConnectionStore(engine, this)
        val store = ControlSessionStore(engine, connections, this, { 1_000_000 })
        val account = controlAccount(JsonArray(listOf(controlSessionJson())))
        val session = account.controls.values.single().sessions.single()
        store.updateAccount(account); store.requestApproval(session)
        store.updateAccount(controlAccount(JsonArray(listOf(controlSessionJson("rejected", 2)))))
        assertNull(store.state.value.confirmation)
        store.confirmApproval(); runCurrent()
        store.updateAccount(account); store.requestApproval(session); store.updateAccount(AccountState())
        assertNull(store.state.value.confirmation)
        assertFalse(engine.calls.any { it.second.text("op") == "accept" })
    }

    @Test fun foreignProfileMediaGrantAndClosedListeningWindowCannotBeApproved() = runTest {
        val engine = Engine(); val connections = ConnectionStore(engine, this)
        val store = ControlSessionStore(engine, connections, this, { 1_000_000 })
        val account = controlAccount(JsonArray(listOf(controlSessionJson(grant = "media_session"))))
        val session = account.controls.values.single().sessions.single()
        store.updateAccount(account); store.requestApproval(session)
        assertEquals("unsupported", store.state.value.notice?.code)
        store.requestApproval(session.copy(profileId = "another"))
        assertEquals("unauthorized", store.state.value.notice?.code)
        val profile = account.controls.values.single().copy(listeningUntil = 999)
        store.updateAccount(account.copy(controls = mapOf("home" to profile)))
        store.requestApproval(session)
        assertEquals("permission_denied", store.state.value.notice?.code)
        assertFalse(engine.calls.any { it.second.text("op") == "accept" })
    }

    @Test fun rejectAndCloseUseSessionProfileEvenWhenAnotherAccountIsSelected() = runTest {
        val engine = Engine(); val connections = ConnectionStore(engine, this)
        val store = ControlSessionStore(engine, connections, this, { 1_000_000 })
        val account = controlAccount(JsonArray(listOf(controlSessionJson()))).copy(selectedId = "another")
        val session = account.controls.values.single().sessions.single()
        store.updateAccount(account); store.reject(session); runCurrent(); store.close(session); runCurrent()
        assertEquals(listOf("reject", "close"), engine.calls.map { it.second.text("op") })
        assertTrue(engine.calls.all { it.second.text("profile_id") == "home" && it.second.text("session_id") == CONTROL_SESSION })
        assertEquals("user_cancelled", engine.calls.last().second.text("reason"))
    }

    @Test fun rememberedChangedKeyBlocksApprovalBeforeCoreAccept() = runTest {
        val engine = Engine(); val secrets = UiTestSecrets(); val dispatcher = StandardTestDispatcher(testScheduler)
        PeerTrustStore(secrets, dispatcher).remember(AuthenticatedPeer(SavedDevice(CONTROL_PEER, "伙伴", "home"), CONTROL_PEER, PEER_KEY_B, CONTROL_SESSION))
        val connections = ConnectionStore(engine, this, secrets, dispatcher, { 1_000_000 })
        connections.reload(); runCurrent()
        val store = ControlSessionStore(engine, connections, this, { 1_000_000 })
        val account = controlAccount(JsonArray(listOf(controlSessionJson())))
        store.updateAccount(account); store.requestApproval(account.controls.values.single().sessions.single()); store.confirmApproval(); runCurrent()
        assertEquals("identity_changed", connections.state.value.notice?.code)
        assertFalse(engine.calls.any { it.second.text("op") == "accept" })
        assertEquals(PEER_KEY_B, connections.state.value.pairingConflict?.publicKey)
    }
}
