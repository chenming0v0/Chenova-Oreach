// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.ui.phonebusiness

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.phone.*
import io.github.chenming0v0.oreach.ui.desktop.desktopCanConnect
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsModifier
import androidx.compose.ui.semantics.SemanticsProperties

class PhoneBusinessContractTest {
    @Test fun phonePageKeepsNormalInsetsAndCentersWideContent() {
        assertEquals(16.dp, phonePageHorizontalPadding(390.dp))
        assertEquals(42.dp, phonePageHorizontalPadding(844.dp))
        assertEquals(16.dp, phonePageHorizontalPadding(600.dp))
        assertEquals(100.dp, phonePageHorizontalPadding(960.dp))
    }

    @Test fun buttonSemanticsMergeTextAndBlockDisabledAccessibilityActivation() {
        var clicks = 0
        val enabled = mutableStateOf(false)
        val action = mutableStateOf<() -> Unit>({ clicks++ })
        val modifier = Modifier.phoneButtonSemantics(enabled, action)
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

    private val target = SavedDevice("same-device", "设备甲", "profile-a")
    private val route = ConnectionRoute("opaque/route:?a=1", "实际线路", RouteSource.SelfHosted, "direct-quic", true, "可用",
        target.profileId, target.id, expiresAt = 1_030_000, grant = SessionPurpose.RemoteControl.wire)
    private fun ready() = UiSnapshot(nowMillis = 1_000_000,
        library = DeviceLibraryState(listOf(target)),
        connection = ConnectionState(info = EngineInfo("test", "ornova/0.2", "local", "key", mapOf("direct_udp" to true)),
            phase = LinkPhase.Idle, selectedDevice = target, routeTarget = target.id, routes = RouteSelection(listOf(route))))

    @Test fun deviceDetailReturnsWhenTheLoadedDirectoryLosesItsDevice() = runTest {
        val profileId = requireNotNull(target.profileId)
        val device = RemoteDevice(profileId, target.id, target.name, "windows", true, true, 2_000)
        val account = AccountState(
            identities = listOf(LoginIdentity(profileId, IdentitySource.SelfHosted, "自有服务器", "alice", "account-a", 1, 2_000)),
            servers = mapOf(profileId to ServerSnapshot(devices = listOf(device))),
            now = 1_000,
            loaded = true,
        )
        val initial = ready().copy(account = account)
        val state = PhoneUiState(this, Actions(initial))
        state.applySnapshot(initial)
        state.openDevice(state.devices.single().id)
        runCurrent()

        val updating = initial.copy(account = account.copy(servers = emptyMap(), busy = true))
        state.applySnapshot(updating)
        assertEquals(target.trustKey, state.detailId)

        state.applySnapshot(updating.copy(account = updating.account.copy(busy = false)))
        assertNull(state.detailId)
        assertEquals(PhoneTab.Devices, state.tab)
        assertNotNull(state.snapshot.savedDevice(target.trustKey))
    }

    @Test fun acceptedLoginAndFailedLoginKeepFormAndNeverAnnounceSuccess() = runTest {
        val actions = Actions(ready())
        val state = PhoneUiState(this, actions)
        val form = PhoneModal.LoginOfficial().apply { account = "alice"; password = "private-input" }
        state.push(form)
        var completed = 0
        actions.reply = { UiResult.Accepted() }
        state.submit(form, UiAction.Login("profile-a", form.account, form.password)) { completed++ }
        runCurrent()
        assertEquals(0, completed); assertSame(form, state.top()); assertFalse(form.closing)
        assertNull(state.toastMessage)
        actions.reply = { UiResult.Unavailable("密码无效") }
        state.submit(form, UiAction.Login("profile-a", form.account, form.password)) { state.pop() }
        runCurrent()
        assertEquals("密码无效", form.error); assertFalse(form.closing)
        assertEquals("private-input", form.password); assertFalse(form.pending)
        assertEquals("密码无效", state.toastMessage?.text)
    }

    @Test fun lateCompletionCannotDismissANewModalAndExitClearsPassword() = runTest {
        val gate = CompletableDeferred<UiResult>()
        val actions = Actions(ready()).apply { reply = { gate.await() } }
        val state = PhoneUiState(this, actions)
        val old = PhoneModal.LoginServer("profile-a").apply { password = "private-input" }
        state.push(old)
        state.submit(old, UiAction.Login(old.profileId, "alice", old.password)) { state.pop() }
        runCurrent(); assertTrue(old.pending)
        state.pop(); assertEquals("", old.password); assertTrue(old.closing)
        val next = PhoneModal.Settings(); state.push(next)
        gate.complete(UiResult.Completed("已完成")); runCurrent()
        assertSame(next, state.top()); assertFalse(next.closing)
        state.finishDismiss(old); assertSame(next, state.top())
    }

    @Test fun sourceAndTargetIsolationBusyAndExpiryAllGateConnecting() {
        val s = ready()
        assertTrue(s.phoneCanConnect(target, route.id))
        assertFalse(s.phoneCanConnect(target.copy(profileId = "profile-b"), route.id))
        assertFalse(s.phoneCanConnect(target.copy(id = "other"), route.id))
        assertFalse(s.copy(connection = s.connection.copy(routesBusy = true)).phoneCanConnect(target, route.id))
        assertFalse(s.copy(nowMillis = 1_040_000).phoneCanConnect(target, route.id))
        assertFalse(s.phoneCanConnect(target, "srv-profile-a"))
    }

    @Test fun bothRootsAcceptTailnetWithoutDirectUdpAndRejectInvalidOrCrossSourceCandidates() {
        val peer = SavedDevice("same-device", "Tailnet伙伴", TAILSCALE_IDENTITY)
        val candidate = route.copy(id = "tailnet-ticket", source = RouteSource.Tailscale, profileId = null, targetDeviceId = peer.id)
        val initial = ready().let { it.copy(connection = it.connection.copy(
            info = it.connection.info!!.copy(capabilities = mapOf("direct_udp" to false, "tailscale" to true)),
            selectedDevice = peer, routes = RouteSelection(listOf(candidate)))) }
        fun check(snapshot: UiSnapshot, expected: Boolean, device: SavedDevice = peer, id: String? = candidate.id) {
            assertEquals(expected, snapshot.phoneCanConnect(device, id))
            assertEquals(expected, snapshot.desktopCanConnect(device, id))
        }
        check(initial, true)
        check(initial, false, id = null)
        check(initial, false, id = "replaced-route")
        check(initial, false, device = peer.copy(profileId = "onexus"))
        check(initial, false, device = peer.copy(id = "another-device"))
        check(initial.copy(nowMillis = candidate.expiresAt!!), false)
        check(initial.copy(connection = initial.connection.copy(routesBusy = true)), false)
        check(initial.copy(media = MediaUiState(phase = MediaPhase.WaitingForFrame,
            authorization = MediaAuthorization("old", "a", "session", "peer", "key", MediaRole.Client, 1u, 2000))), false)
        listOf(candidate.copy(available = false), candidate.copy(expiresAt = null),
            candidate.copy(targetDeviceId = "another-device"), candidate.copy(profileId = "onexus"),
            candidate.copy(grant = SessionPurpose.Diagnostic.wire), candidate.copy(source = RouteSource.Direct),
            candidate.copy(source = RouteSource.SelfHosted, profileId = TAILSCALE_IDENTITY)).forEach { invalid ->
            check(initial.copy(connection = initial.connection.copy(routes = RouteSelection(listOf(invalid)))), false)
        }
        for (source in listOf(RouteSource.Official, RouteSource.SelfHosted)) {
            val accountRoute = route.copy(source = source, available = false)
            val onexus = initial.copy(connection = initial.connection.copy(selectedDevice = target,
                routes = RouteSelection(listOf(accountRoute, candidate))))
            check(onexus, false, target, accountRoute.id)
            check(onexus, false, target, candidate.id)
            check(onexus.copy(connection = onexus.connection.copy(routes = RouteSelection(listOf(accountRoute.copy(available = true))))), true, target, accountRoute.id)
        }
    }

    @Test fun selectedExpiredRouteIsNotSilentlyReplacedOnSnapshotUpdate() = runTest {
        val s = ready()
        val state = PhoneUiState(this)
        val picker = PhoneModal.ConnectRoute(target.trustKey, DeviceMode.View, route.id)
        state.modals.add(picker)
        val replacement = route.copy(id = "new-ticket", expiresAt = 1_080_000)
        state.applySnapshot(s.copy(nowMillis = 1_040_000, connection = s.connection.copy(routes = RouteSelection(listOf(replacement)))))
        assertEquals(route.id, picker.pick)
        assertFalse(state.snapshot.phoneCanConnect(target, picker.pick))
    }

    @Test fun openPickerQueriesAReplacementWhenItsTailnetRouteExpires() = runTest {
        val peer = SavedDevice("tailnet-peer", "Tailnet伙伴", TAILSCALE_IDENTITY)
        val candidate = route.copy(id = "tailnet-ticket", source = RouteSource.Tailscale, profileId = null, targetDeviceId = peer.id)
        val base = ready()
        val initial = base.copy(library = DeviceLibraryState(listOf(peer)), connection = base.connection.copy(
            selectedDevice = peer, routeTarget = peer.id, routes = RouteSelection(listOf(candidate))))
        val actions = Actions(initial)
        val state = PhoneUiState(this, actions)
        val picker = PhoneModal.ConnectRoute(peer.trustKey, DeviceMode.Control, candidate.id)
        state.modals.add(picker)
        state.applySnapshot(initial)
        runCurrent()
        assertTrue(actions.calls.isEmpty())

        val expired = initial.copy(nowMillis = requireNotNull(candidate.expiresAt))
        actions.state.value = expired
        state.applySnapshot(expired)
        runCurrent()
        state.applySnapshot(expired.copy(nowMillis = expired.nowMillis + 1))
        runCurrent()
        assertEquals(listOf<UiAction>(UiAction.Discover(peer)), actions.calls)
        assertFalse(state.snapshot.phoneCanConnect(peer, candidate.id))

        val fresh = candidate.copy(id = "fresh-tailnet-ticket", expiresAt = expired.nowMillis + 30_000)
        state.applySnapshot(expired.copy(connection = expired.connection.copy(routes = RouteSelection(listOf(fresh)))))
        assertSame(picker, state.top())
        assertEquals(fresh.id, picker.pick)
        assertTrue(state.snapshot.phoneCanConnect(peer, fresh.id))
        assertEquals(listOf<UiAction>(UiAction.Discover(peer)), actions.calls)
    }

    @Test fun expiryAtConnectReturnsToPickerAndRequiresConfirmationOfTheNewRoute() = runTest {
        val initial = ready()
        val expired = initial.copy(nowMillis = requireNotNull(route.expiresAt))
        val fresh = route.copy(id = "fresh-ticket", expiresAt = expired.nowMillis + 30_000)
        val actions = Actions(initial).apply {
            reply = { action ->
                if (action == UiAction.Discover(target)) {
                    state.value = expired.copy(connection = expired.connection.copy(routes = RouteSelection(listOf(fresh))))
                    UiResult.Accepted()
                } else {
                    state.value = expired
                    UiResult.Unavailable("线路已过期", "route_expired")
                }
            }
        }
        val state = PhoneUiState(this, actions)
        val picker = PhoneModal.ConnectRoute(target.trustKey, DeviceMode.View, route.id)
        state.modals.add(picker)
        state.applySnapshot(initial)
        state.startConnect(target.name, target.trustKey, mode = picker.mode, line = state.line(route.id))
        runCurrent()

        assertSame(picker, state.top())
        assertEquals(fresh.id, picker.pick)
        assertTrue(state.snapshot.phoneCanConnect(target, fresh.id))
        assertEquals(listOf(UiAction.Connect(target, route.id, UiSessionMode.View, true), UiAction.Discover(target)), actions.calls)
    }

    @Test fun viewConnectPassesTheOpaqueRouteAndSavedDeviceWithoutRewriting() = runTest {
        val actions = Actions(ready())
        val state = PhoneUiState(this, actions); state.applySnapshot(actions.state.value)
        state.startConnect(target.name, target.trustKey, mode = DeviceMode.View, line = state.line(route.id))
        runCurrent()
        val connect = assertIs<UiAction.Connect>(actions.calls.single())
        assertEquals(target, connect.device); assertEquals(route.id, connect.routeId)
        assertEquals(UiSessionMode.View, connect.mode); assertTrue(connect.userConfirmed)
        assertFalse(assertIs<PhoneModal.Connect>(state.top()).done)
        state.pop(); runCurrent(); assertSame(UiAction.Stop, actions.calls.last())
    }

    @Test fun assistErrorsUseOnlyTheBottomToastAndKeepVerificationEditable() = runTest {
        val actions = Actions(ready())
        val state = PhoneUiState(this, actions)
        state.selectTab(PhoneTab.Assist)
        actions.reply = { UiResult.Unavailable("本机被控尚未就绪") }
        state.perform(UiAction.IssueAssistCode("profile-a"))
        runCurrent()
        assertEquals(ToastMessage(1, "本机被控尚未就绪"), state.toastMessage)
        assertNull(state.actionError)
        state.dismissToast(1)
        state.applySnapshot(actions.state.value)
        assertNull(state.toastMessage)

        val form = PhoneModal.Assist("123456789").apply { code = "TEMP123456" }
        state.push(form)
        actions.reply = { UiResult.Unavailable("验证码不正确") }
        state.submit(form, UiAction.Assist("profile-a", form.partnerId, form.code, verifyOnly = true))
        runCurrent()
        assertEquals(ToastMessage(2, "验证码不正确"), state.toastMessage)
        assertNull(state.actionError)
        assertNull(form.error)
        assertFalse(form.pending)
        assertEquals("TEMP123456", form.code)
    }

    @Test fun assistReportsAsyncFailuresOnceAndAllowsTheSameFailureOnRetry() = runTest {
        val initial = ready()
        val state = PhoneUiState(this, Actions(initial))
        state.selectTab(PhoneTab.Assist)
        state.perform(UiAction.Assist("profile-a", "123456789", "TEMP123456"))
        runCurrent()
        assertNull(state.toastMessage)
        val error = Notice("timeout", "连接超时")
        val failed = initial.copy(connection = initial.connection.copy(notice = error))
        state.applySnapshot(failed)
        assertEquals(ToastMessage(1, error.message), state.toastMessage)
        state.dismissToast(1)
        state.applySnapshot(failed.copy(nowMillis = initial.nowMillis + 1000))
        state.applySnapshot(initial.copy(media = initial.media.copy(notice = error)))
        assertNull(state.toastMessage)
        state.applySnapshot(initial)
        state.applySnapshot(failed)
        assertEquals(ToastMessage(2, error.message), state.toastMessage)
        state.applySnapshot(failed.copy(media = initial.media.copy(notice = Notice("capture_revoked", "共享已停止"))))
        assertEquals(ToastMessage(3, "共享已停止"), state.toastMessage)
    }

    @Test fun assistDiscoversExplicitSourceAndNeverSendsTheUiKeyAsDeviceId() = runTest {
        val actions = Actions(ready().copy(account = AccountState(now = 1000, identities = listOf(
            LoginIdentity("profile-a", IdentitySource.SelfHosted, "甲", "alice", "account", 10, 2000)))))
        val state = PhoneUiState(this, actions); state.applySnapshot(actions.state.value)
        val form = state.startAssistLookup(target.id)
        state.discoverAssist(form); runCurrent()
        val discover = assertIs<UiAction.Discover>(actions.calls.single())
        assertEquals(target.id, discover.device.id)
        assertEquals("profile-a", discover.device.profileId)
        assertEquals(target.trustKey, assertIs<PhoneModal.ConnectRoute>(state.top()).deviceId)
    }

    @Test fun explicitReconnectWaitsForPreparationThenRequiresNewConfirmation() = runTest {
        val gate = CompletableDeferred<UiResult>()
        val actions = Actions(ready()).apply { reply = { gate.await() } }
        val state = PhoneUiState(this, actions); state.applySnapshot(actions.state.value)
        val old = PhoneModal.RoutePick(); state.push(old)
        state.failSwitch(target.trustKey, DeviceMode.View); runCurrent()
        assertSame(old, state.top()); assertTrue(old.pending)
        assertIs<UiAction.PrepareReconnect>(actions.calls.single())
        gate.complete(UiResult.Accepted("查询中")); runCurrent()
        val picker = assertIs<PhoneModal.ConnectRoute>(state.top())
        assertEquals(DeviceMode.View, picker.mode); assertNull(picker.pick)
        assertTrue(actions.calls.none { it is UiAction.Connect })
    }

    @Test fun firstFrameClosesThePickerStackWithoutStoppingTheSession() = runTest {
        val actions = Actions(ready())
        val state = PhoneUiState(this, actions); state.applySnapshot(actions.state.value)
        state.modals.add(PhoneModal.ConnectRoute(target.trustKey, DeviceMode.View, route.id))
        state.startConnect(target.name, target.trustKey, mode = DeviceMode.View, line = state.line(route.id)); runCurrent()
        val connect = assertIs<PhoneModal.Connect>(state.top())
        val auth = MediaAuthorization(route.id, "profile-a", "session", target.id, "key", MediaRole.Client, 1u, 2000)
        state.applySnapshot(ready().copy(mode = UiSessionMode.View, media = MediaUiState(authorization = auth, phase = MediaPhase.Streaming, firstFrame = true)))
        assertTrue(connect.closing); assertEquals(1, state.modals.size)
        state.finishDismiss(connect); assertTrue(state.modals.isEmpty())
        assertTrue(actions.calls.none { it == UiAction.Stop })
        assertEquals(DeviceMode.View, state.session?.mode)
    }

    @Test fun cancelWaitsForResourceReleaseAndStopFailureRemainsVisible() = runTest {
        val actions = Actions(ready())
        val state = PhoneUiState(this, actions); state.applySnapshot(actions.state.value)
        state.startConnect(target.name, target.trustKey, mode = DeviceMode.Control, line = state.line(route.id)); runCurrent()
        val modal = assertIs<PhoneModal.Connect>(state.top())
        actions.state.value = ready().copy(connection = ready().connection.copy(phase = LinkPhase.Stopping, busy = true))
        state.pop(); runCurrent()
        assertTrue(modal.cancelling); assertTrue(modal.pending); assertFalse(modal.closing)
        state.applySnapshot(ready().copy(connection = ready().connection.copy(phase = LinkPhase.Failed, notice = Notice("stop_failure", "停止失败"))))
        assertFalse(modal.cancelling); assertFalse(modal.pending); assertFalse(modal.closing)
        assertEquals("停止失败", modal.error)
        actions.state.value = ready()
        state.pop(); runCurrent()
        assertTrue(modal.closing)
    }

    @Test fun clipboardImportOnlyPrefillsAndHostCopyUsesActualRegistration() {
        val form = PhoneModal.AddServer()
        assertFalse(importPhoneServer(form, "arbitrary-secret"))
        assertEquals("", form.url)
        val fp = "ab".repeat(32)
        assertTrue(importPhoneServer(form, "服务器 URL: https://real.example\n证书 DER SHA-256: $fp"))
        assertEquals("https://real.example", form.url); assertEquals(fp, form.fp)
        assertEquals(1, form.step); assertNull(form.savedProfileId)
        assertNull(UiSnapshot().phoneHostCopy())
        val identity = LoginIdentity("p", IdentitySource.Official, "官方", "alice", "a", 10, 2000)
        val host = ControlProfile("p", IdentitySource.Official, "https://real.example", "i", "a", "actual-host", true, 2000, 1100, 1100, 1100, emptyList())
        val value = UiSnapshot(account = AccountState(now = 1000, identities = listOf(identity), controls = mapOf("p" to host)), nowMillis = 1_000_000)
        assertEquals("actual-host", value.phoneHostCopy())
    }

    @Test fun registrationPasswordsAndInvitesClearOnSubmitAndLeave() = runTest {
        val state = PhoneUiState(this)
        val form = PhoneModal.RegisterAccount("profile-a")
        form.draft.username = "alice"
        form.draft.password = "private-password-12"
        form.draft.inviteCode = "private-invite-code"
        state.push(form)
        val action = form.draft.takeAction(form.profileId)
        assertIs<UiAction.RegisterAccount>(action)
        assertEquals("alice", form.draft.username)
        assertEquals("", form.draft.password)
        assertEquals("", form.draft.inviteCode)
        form.draft.password = "retry-password-12"
        form.draft.inviteCode = "retry-invite-code"
        state.pop()
        assertTrue(form.closing)
        assertEquals("", form.draft.password)
        assertEquals("", form.draft.inviteCode)
    }

    @Test fun identityActionsAndNavigationInvalidatePagePasswordReads() = runTest {
        val actions = Actions(ready())
        val state = PhoneUiState(this, actions)
        var hidden = 0
        val hide: () -> Unit = { hidden++ }
        state.registerPasswordHider(hide)
        val before = state.passwordEpoch
        state.perform(UiAction.PinIdentity("profile-a"))
        assertEquals(1, hidden)
        runCurrent()
        assertTrue(state.passwordEpoch > before)
        val pinned = state.passwordEpoch
        state.selectTab(PhoneTab.Servers); assertTrue(state.passwordEpoch > pinned)
        assertTrue(UiAction.SaveProfile("甲", "https://a.example").clearsPhonePassword())
        assertTrue(UiAction.LogoutAll.clearsPhonePassword())
        assertFalse(UiAction.SelectRoute(route.id).clearsPhonePassword())
        state.unregisterPasswordHider(hide)
        val key = PhoneModal.LoginTs().apply { this.key = "private-key" }
        state.push(key); state.pop(); assertEquals("", key.key)
        state.finishDismiss(key)
        val scan = PhoneModal.Scan(); state.push(scan); state.pop(); assertTrue(state.modals.isEmpty())
    }

    private class Actions(snapshot: UiSnapshot) : UiActions {
        override val state = MutableStateFlow(snapshot)
        val calls = mutableListOf<UiAction>()
        var reply: suspend (UiAction) -> UiResult = { UiResult.Accepted() }
        override suspend fun dispatch(action: UiAction): UiResult { calls += action; return reply(action) }
    }
}
