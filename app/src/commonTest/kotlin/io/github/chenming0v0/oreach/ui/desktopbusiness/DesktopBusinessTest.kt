// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.ui.desktopbusiness

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.desktop.*
import io.github.chenming0v0.oreach.ui.integration.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsModifier
import androidx.compose.ui.semantics.SemanticsProperties

class DesktopBusinessTest {
    @Test fun buttonSemanticsMergeTextAndBlockDisabledAccessibilityActivation() {
        var clicks = 0
        val enabled = mutableStateOf(false)
        val action = mutableStateOf<() -> Unit>({ clicks++ })
        val modifier = Modifier.desktopButtonSemantics(enabled, action)
        val element = modifier.foldIn(emptyList<SemanticsModifier>()) { found, item ->
            if (item is SemanticsModifier) found + item else found
        }.single()
        val cachedClick = element.semanticsConfiguration[SemanticsActions.OnClick].action!!
        for (next in listOf(false, true, false)) {
            enabled.value = next
            val config = element.semanticsConfiguration
            assertTrue(config.isMergingSemanticsOfDescendants)
            assertEquals(Role.Button, config[SemanticsProperties.Role])
            assertEquals(!next, config.contains(SemanticsProperties.Disabled))
            assertEquals(next, cachedClick())
        }
        assertEquals(1, clicks)
        action.value = { clicks += 10 }
        enabled.value = true
        assertTrue(cachedClick())
        assertEquals(11, clicks)
    }

    private val target = SavedDevice("same-device", "伙伴", "a")
    private val route = ConnectionRoute("opaque:ticket/01?actual", "真实候选", RouteSource.SelfHosted,
        "direct-quic", true, "可用", "a", target.id, expiresAt = 1_030_000, grant = SessionPurpose.RemoteControl.wire)
    private fun ready() = UiSnapshot(nowMillis = 1_000_000,
        connection = ConnectionState(info = EngineInfo("test", "ornova/0.2", "local", "pk", mapOf("direct_udp" to true)),
            phase = LinkPhase.Idle, selectedDevice = target, routeTarget = target.id, routes = RouteSelection(listOf(route))))

    private class Actions(initial: UiSnapshot, var answer: suspend (UiAction) -> UiResult = { UiResult.Accepted() }) : UiActions {
        override val state = MutableStateFlow(initial)
        val calls = mutableListOf<UiAction>()
        override suspend fun dispatch(action: UiAction): UiResult { calls += action; return answer(action) }
    }

    @Test fun formChangesAreObservableAndFailureKeepsInput() = runTest {
        val actions = Actions(ready()) { UiResult.Unavailable("账号无效") }
        val model = DesktopModel(this, actions)
        val form = LoginOfficialModal("alice", "keep-on-error")
        model.openModal(form)
        val writes = mutableSetOf<Any>()
        Snapshot.observe(readObserver = null, writeObserver = { writes += it }) {
            form.account = "bob"; form.password = "edited"; form.error = "error"; form.busy = true
        }
        assertEquals(4, writes.size)
        form.busy = false
        model.submit(form, UiAction.Login("a", form.account, form.password)) { fail("失败不得走完成回调") }
        runCurrent()
        assertEquals("bob", form.account)
        assertEquals("edited", form.password)
        assertEquals("账号无效", form.error)
        assertTrue(form.visible)
        model.closeModal()
        assertEquals("", form.password)
        assertFalse(form.visible)
    }

    @Test fun registrationPasswordsAndInvitesClearWhenDialogCloses() = runTest {
        val model = DesktopModel(this)
        val form = RegistrationAccountModal("profile-a")
        model.openModal(form)
        form.draft.username = "alice"
        form.draft.password = "private-password-12"
        form.draft.inviteCode = "private-invite-code"
        model.closeModal()
        assertEquals("alice", form.draft.username)
        assertEquals("", form.draft.password)
        assertEquals("", form.draft.inviteCode)
    }

    @Test fun lateLoginCompletionDoesNotDismissANewDialog() = runTest {
        val reply = CompletableDeferred<UiResult>()
        val actions = Actions(ready()) { reply.await() }
        val model = DesktopModel(this, actions)
        val old = LoginOfficialModal("alice", "password")
        model.openModal(old)
        model.submit(old, UiAction.Login("a", old.account, old.password)) { model.completeLogin(old) }
        runCurrent()
        model.closeModal()
        val next = AddServerModal()
        model.openModal(next)
        reply.complete(UiResult.Completed("成功"))
        runCurrent()
        assertSame(next, model.modals.last())
        assertTrue(next.visible)
        assertEquals("", old.password)
    }

    @Test fun realRouteAndProfileAreForwardedOnceWithViewMode() = runTest {
        val actions = Actions(ready())
        val model = DesktopModel(this, actions)
        model.applySnapshot(ready())
        val line = model.line(route.id)!!
        repeat(2) { model.startConnect(ConnectTarget(target.name, target.trustKey), line, "view") }
        runCurrent()
        val call = actions.calls.filterIsInstance<UiAction.Connect>().single()
        assertEquals(target, call.device)
        assertEquals(route.id, call.routeId)
        assertEquals(UiSessionMode.View, call.mode)
        assertTrue(call.userConfirmed)
        assertTrue(actions.calls.none { it is UiAction.SetInputEnabled })
    }

    @Test fun sameDeviceInAnotherProfileAndExpiredRouteCannotConnect() = runTest {
        val initial = ready()
        val actions = Actions(initial)
        val model = DesktopModel(this, actions)
        model.applySnapshot(initial)
        val original = model.line(route.id)!!
        val foreign = target.copy(profileId = "b")
        model.applySnapshot(initial.copy(connection = initial.connection.copy(selectedDevice = foreign)))
        assertTrue(model.reachable(model.desktopTarget(foreign)).isEmpty())
        model.startConnect(ConnectTarget("伙伴", foreign.trustKey), original, "control")
        model.applySnapshot(initial.copy(nowMillis = 1_040_000))
        model.startConnect(ConnectTarget("伙伴", target.trustKey), original, "control")
        runCurrent()
        assertTrue(actions.calls.none { it is UiAction.Connect })
    }

    @Test fun mediaMountsAtAuthorizationAndProgressWaitsForMatchingFirstFrame() = runTest {
        val model = DesktopModel(this)
        val modal = ConnectModal(ConnectTarget(target.name, target.trustKey), route.id, "view",
            PathInfo("路线", "", "server", listOf("1", "2", "3", "4"), false, ""))
        model.modals += modal
        val auth = MediaAuthorization(route.id, "a", "session", target.id, "key", MediaRole.Client, 1u, 2000)
        val waiting = ready().copy(mode = UiSessionMode.View, media = MediaUiState(authorization = auth, phase = MediaPhase.WaitingForFrame, viewOnly = true))
        model.applySnapshot(waiting)
        assertTrue(model.sessionOpen)
        assertTrue(modal.visible)
        assertFalse(modal.done)
        model.applySnapshot(waiting.copy(media = waiting.media.copy(phase = MediaPhase.Streaming, firstFrame = true, authorization = auth.copy(profileId = "b"))))
        assertFalse(modal.done)
        model.applySnapshot(waiting.copy(media = waiting.media.copy(phase = MediaPhase.Streaming, firstFrame = true)))
        assertTrue(modal.done)
        assertFalse(modal.visible)
        assertFalse(model.snapshot.inputAllowed)
    }

    @Test fun cancellingRouteDiscoveryTargetsOnlyThePickerAndKeepsExitUntilHidden() = runTest {
        val actions = Actions(ready())
        val model = DesktopModel(this, actions)
        val modal = ConnectRouteModal(target.trustKey, "control", null, target)
        model.openModal(modal)
        runCurrent()
        assertIs<UiAction.Discover>(actions.calls.single())
        model.closeModal()
        runCurrent()
        assertEquals(listOf<UiAction>(UiAction.Discover(target), UiAction.CancelDiscovery(target.trustKey)), actions.calls)
        assertTrue(modal in model.modals)
        model.finishModal(modal)
        assertTrue(model.modals.isEmpty())
    }

    @Test fun reconnectRequiresFreshChoiceWithoutAutomaticConnect() = runTest {
        val actions = Actions(ready())
        val model = DesktopModel(this, actions)
        model.applySnapshot(ready())
        val old = ConnectModal(ConnectTarget(target.name, target.trustKey), route.id, "view", model.pathOf(model.line(route.id)!!))
        model.modals += old
        model.reconnect(old)
        runCurrent()
        val request = actions.calls.filterIsInstance<UiAction.PrepareReconnect>().single()
        assertEquals(target, request.device)
        assertEquals(UiSessionMode.View, request.mode)
        assertIs<ConnectRouteModal>(model.modals.last())
        assertTrue(actions.calls.none { it is UiAction.Connect })
    }

    @Test fun selectedRouteIsNotReplacedWhenItExpires() = runTest {
        val model = DesktopModel(this)
        val picker = ConnectRouteModal(target.trustKey, "control", null, target)
        picker.requested = true
        model.modals += picker
        model.applySnapshot(ready())
        assertEquals(route.id, picker.pick)
        model.applySnapshot(ready().copy(connection = ready().connection.copy(routes = RouteSelection(listOf(route.copy(id = "new-ticket"))))))
        assertEquals(route.id, picker.pick)
    }

    @Test fun outgoingSessionIsNotAnIncomingController() = runTest {
        val model = DesktopModel(this)
        val auth = MediaAuthorization(route.id, "a", "session", target.id, "key", MediaRole.Client, 1u, 2000)
        model.applySnapshot(ready().copy(media = MediaUiState(authorization = auth, phase = MediaPhase.Streaming, firstFrame = true)))
        assertTrue(model.isMineControlled(model.desktopTarget(target)))
        assertTrue(model.controllers(model.desktopTarget(target)).isEmpty())
    }

    @Test fun clipboardUsesSharedCredentialParserAndDoesNotTrustPlainHttp() {
        val pin = "ab".repeat(32)
        val code = parseDesktopCredential("服务器 URL: https://home.example:443/\n证书 DER SHA-256: $pin")
        assertEquals("https://home.example", code.url)
        assertEquals(pin, code.fingerprint)
        assertFails { parseDesktopCredential("服务器 URL: http://home.example\n证书 DER SHA-256: $pin") }
        assertFails { parseDesktopCredential("{\"url\":\"https://home.example\"}") }
    }

    @Test fun menuTracksButtonAndStaysInsideViewport() {
        val viewport = IntSize(900, 600)
        val menu = IntSize(300, 260)
        assertEquals(IntOffset(480, 46), desktopMenuPosition(Rect(742f, 8f, 780f, 40f), menu, viewport, 6, 8, false))
        assertEquals(IntOffset(592, 294), desktopMenuPosition(Rect(880f, 560f, 918f, 592f), menu, viewport, 6, 8, true))
        assertEquals(IntOffset(8, 40), desktopMenuPosition(Rect(-10f, 2f, 28f, 34f), menu, viewport, 6, 8, false))
    }
}
