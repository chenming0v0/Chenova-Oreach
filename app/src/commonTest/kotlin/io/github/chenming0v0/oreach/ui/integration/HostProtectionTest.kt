// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.desktop.*
import io.github.chenming0v0.oreach.ui.phone.ConnectPath
import io.github.chenming0v0.oreach.ui.phone.DeviceMode
import io.github.chenming0v0.oreach.ui.phone.PhoneModal
import io.github.chenming0v0.oreach.ui.phone.PhoneUiState
import io.github.chenming0v0.oreach.ui.phone.SourceKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class HostProtectionTest {
    @Test fun protectionDefaultsToEnabledAndRuntimeStartupRestoresSavedOptOut() = runTest {
        val secrets = HostProtectionSecrets()
        val first = HostProtectionFixture(this, secrets)
        try {
            assertTrue(first.runtime.state.value.hostProtection.enabled)
            assertFalse(first.runtime.state.value.hostProtection.loaded)
            first.runtime.start()
            val loaded = first.runtime.state.first { it.hostProtection.loaded }
            assertTrue(loaded.hostProtection.enabled)
            assertFalse(loaded.hostProtected)
            assertIs<UiResult.Completed>(first.runtime.dispatch(UiAction.SetHostProtection(false)))
            assertFalse(first.runtime.state.value.hostProtection.enabled)
            assertEquals("false", secrets.values[HOST_PROTECTION_KEY])
        } finally { first.close() }

        val reopened = HostProtectionFixture(this, secrets)
        try {
            reopened.runtime.start()
            val loaded = reopened.runtime.state.first { it.hostProtection.loaded }
            assertFalse(loaded.hostProtection.enabled)
            assertNull(loaded.hostProtection.error)
            assertEquals("false", secrets.values[HOST_PROTECTION_KEY])
        } finally { reopened.close() }
    }

    @Test fun failedPreferenceWriteKeepsBothTheCurrentAndPersistedChoice() = runTest {
        for (enabled in listOf(true, false)) {
            val secrets = HostProtectionSecrets().apply { values[HOST_PROTECTION_KEY] = enabled.toString() }
            val h = HostProtectionFixture(this, secrets)
            try {
                h.loadProtection()
                secrets.failWrites = true
                val result = assertIs<UiResult.Unavailable>(h.runtime.dispatch(UiAction.SetHostProtection(!enabled)))
                val failed = h.runtime.state.value.hostProtection
                assertEquals(enabled, failed.enabled)
                assertTrue(failed.loaded)
                assertFalse(failed.saving)
                assertEquals(result.reason, failed.error)
                assertEquals(enabled.toString(), secrets.values[HOST_PROTECTION_KEY])
                secrets.failWrites = false
                assertIs<UiResult.Completed>(h.runtime.dispatch(UiAction.SetHostProtection(!enabled)))
                assertEquals(!enabled, h.runtime.state.value.hostProtection.enabled)
                assertNull(h.runtime.state.value.hostProtection.error)
                assertEquals((!enabled).toString(), secrets.values[HOST_PROTECTION_KEY])
            } finally { h.close() }
        }
    }

    @Test fun dispatchRejectsConfigurationUsingActualMediaWhilePublishedSnapshotIsStillIdle() = runTest {
        val actions = listOf<(ServerProfile, SavedDevice) -> UiAction>(
            { _, _ -> UiAction.SetHostProtection(false) },
            { _, _ -> UiAction.SetTheme(ThemeMode.Light) },
            { profile, _ -> UiAction.SaveProfile("远程改名", profile.url, existingProfileId = profile.id) },
            { profile, _ -> UiAction.RemoveProfile(profile.id) },
            { profile, _ -> UiAction.Login(profile.id, "alice", "remote-password") },
            { _, _ -> UiAction.LogoutAll }, { _, _ -> UiAction.PinIdentity(null) },
            { _, _ -> UiAction.ClearRecent }, { _, device -> UiAction.RemoveRecent(device) },
            { _, device -> UiAction.ToggleFavorite(device) },
            { _, _ -> UiAction.LoginTailscaleKey("tskey-remote") },
            { _, _ -> UiAction.SaveNextStreamConfiguration(StreamPreference(fps = 120)) },
        )
        for (actionFor in actions) {
            val h = HostProtectionFixture(this)
            try {
                h.loadProtection()
                assertIs<UiResult.Completed>(h.runtime.dispatch(UiAction.SaveProfile("家里", "https://home.example")))
                val profile = assertNotNull(h.runtime.state.value.account.selected)
                val device = SavedDevice(CONTROL_PEER, "伙伴电脑", profile.id)
                h.runtime.library.connected(device, 1_000_000, "家里").join()
                val stale = h.snapshot()
                val saved = h.secrets.values.toMap()
                val stream = h.runtime.media.streamConfigurations.state.value
                val authorization = h.authorize()
                runCurrent()
                assertEquals(MediaPhase.HostActive, h.runtime.media.state.value.phase)
                assertEquals(authorization, h.runtime.media.state.value.authorization)
                // 每个动作独立保留旧快照，避免前一个动作的发布掩盖后续拦截错误。
                assertSame(stale, h.runtime.state.value)
                assertNull(stale.media.authorization)
                assertFalse(stale.hostProtected)
                val calls = h.engine.calls.toList()
                assertProtected(h.runtime.dispatch(actionFor(profile, device)))
                runCurrent()
                assertEquals(saved, h.secrets.values)
                assertEquals(stale.account, h.runtime.accounts.state.value)
                assertEquals(stale.library, h.runtime.library.state.value)
                assertEquals(stale.theme, h.runtime.state.value.theme)
                assertEquals(stream, h.runtime.media.streamConfigurations.state.value)
                assertEquals(calls, h.engine.calls)
                assertEquals(0, h.platform.interrupts)
                assertEquals(0, h.platform.releases)
            } finally { h.close() }
        }
    }

    @Test fun hostRemainsProtectedThroughAuthorizationStoppingAndClosedUntilPlatformRelease() = runTest {
        val h = HostProtectionFixture(this, holdRelease = true)
        try {
            h.loadProtection()
            h.platform.startWait = CompletableDeferred()
            val authorization = h.authorize()
            assertEquals(MediaPhase.Authorized, h.runtime.media.state.value.phase)
            assertTrue(h.snapshot().hostProtected)
            assertProtected(h.runtime.dispatch(UiAction.SetHostProtection(false)))
            runCurrent()
            assertEquals(MediaPhase.AwaitingPermission, h.runtime.media.state.value.phase)
            assertTrue(h.snapshot().hostProtected)
            h.platform.startWait!!.complete(Unit)
            runCurrent()
            assertEquals(MediaPhase.HostActive, h.runtime.media.state.value.phase)
            assertTrue(h.snapshot().hostProtected)

            val beforeWindows = h.engine.calls.toList()
            for (window in UiWindowAction.entries) {
                assertIs<UiResult.Completed>(h.runtime.dispatch(UiAction.Window(window)))
            }
            assertEquals(UiWindowAction.entries.toList(), h.windows)
            assertEquals(beforeWindows, h.engine.calls)
            assertEquals(0, h.platform.interrupts)
            assertIs<UiResult.Accepted>(h.runtime.dispatch(UiAction.Stop))
            assertEquals(MediaPhase.Stopping, h.runtime.media.state.value.phase)
            assertTrue(h.runtime.state.value.hostProtected)
            assertProtected(h.runtime.dispatch(UiAction.SetTheme(ThemeMode.Light)))
            runCurrent()

            assertTrue(h.releaseEntered.isCompleted)
            assertEquals(MediaPhase.Closed, h.runtime.media.state.value.phase)
            assertEquals(authorization, h.runtime.media.state.value.authorization)
            assertTrue(h.runtime.media.state.value.retainsResources)
            assertTrue(h.runtime.media.state.value.stopBusy)
            assertEquals(LinkPhase.Idle, h.runtime.connections.state.value.phase)
            assertEquals(0, h.platform.releases)
            assertTrue(h.snapshot().hostProtected)
            assertProtected(h.runtime.dispatch(UiAction.SetHostProtection(false)))
            assertProtected(h.runtime.dispatch(UiAction.SaveProfile("远程配置", "https://remote.example")))

            h.allowRelease.complete(Unit)
            runCurrent()
            assertEquals(1, h.platform.interrupts)
            assertEquals(1, h.platform.releases)
            assertFalse(h.runtime.media.state.value.retainsResources)
            assertFalse(h.runtime.media.state.value.stopBusy)
            assertEquals(MediaPhase.Closed, h.runtime.media.state.value.phase)
            // 发布快照仍停在回收阶段时，放行也必须依据已释放的真实状态。
            assertTrue(h.runtime.state.value.hostProtected)
            assertIs<UiResult.Completed>(h.runtime.dispatch(UiAction.SetTheme(ThemeMode.Light)))
            assertFalse(h.runtime.state.value.hostProtected)
            assertEquals(ThemeMode.Light, h.runtime.state.value.theme)
            assertIs<UiResult.Completed>(h.runtime.dispatch(UiAction.SaveProfile("已解锁", "https://unlocked.example")))
            assertEquals("已解锁", h.runtime.state.value.account.selected?.name)
        } finally { h.close() }
    }

    @Test fun failedNativeStopOrPlatformReleaseKeepsProtectionUntilSuccessfulRetry() = runTest {
        for (nativeStopFails in listOf(true, false)) {
            val h = HostProtectionFixture(this)
            try {
                h.loadProtection()
                val authorization = h.authorize()
                runCurrent()
                h.engine.stopBusy = nativeStopFails
                h.platform.releaseBusy = !nativeStopFails
                assertIs<UiResult.Accepted>(h.runtime.dispatch(UiAction.Stop))
                runCurrent()
                val failed = h.snapshot()
                assertEquals(MediaPhase.Stopping, failed.media.phase)
                assertEquals(authorization, failed.media.authorization)
                assertTrue(failed.media.retainsResources)
                assertFalse(failed.media.stopBusy)
                assertNotNull(failed.media.notice)
                assertTrue(failed.hostProtected)
                assertProtected(h.runtime.dispatch(UiAction.SetHostProtection(false)))
                assertProtected(h.runtime.dispatch(UiAction.SetTheme(ThemeMode.Light)))

                h.engine.stopBusy = false
                h.platform.releaseBusy = false
                assertIs<UiResult.Accepted>(h.runtime.dispatch(UiAction.Stop))
                runCurrent()
                assertFalse(h.runtime.media.state.value.retainsResources)
                assertEquals(if (nativeStopFails) 1 else 2, h.platform.releases)
                assertFalse(h.snapshot().hostProtected)
                assertIs<UiResult.Completed>(h.runtime.dispatch(UiAction.SetHostProtection(false)))
            } finally { h.close() }
        }
    }

    @Test fun clientStreamingRemainsConfigurableWithProtectionEnabled() = runTest {
        val h = HostProtectionFixture(this)
        try {
            h.loadProtection()
            val authorization = h.authorize("client")
            runCurrent()
            val active = h.snapshot()
            assertTrue(active.hostProtection.enabled)
            assertTrue(active.streaming)
            assertFalse(active.hostProtected)
            assertIs<UiResult.Completed>(h.runtime.dispatch(UiAction.SetTheme(ThemeMode.Light)))
            assertIs<UiResult.Completed>(h.runtime.dispatch(UiAction.SaveProfile("控制端配置", "https://client.example")))
            assertIs<UiResult.Completed>(h.runtime.dispatch(UiAction.SetHostProtection(false)))
            assertIs<UiResult.Completed>(h.runtime.dispatch(UiAction.SetHostProtection(true)))
            assertTrue(h.runtime.state.value.streaming)
            assertFalse(h.runtime.state.value.hostProtected)
            assertEquals(authorization, h.runtime.media.state.value.authorization)
            assertEquals(0, h.platform.interrupts)
            assertEquals(0, h.platform.releases)
            assertFalse(h.engine.calls.any { it.first == "disconnect" || it.first == "media.stop" })
        } finally { h.close() }
    }

    @Test fun optingOutAllowsHostConfigurationAndReenablingImmediatelyBlocksFurtherChanges() = runTest {
        val h = HostProtectionFixture(this)
        try {
            h.loadProtection()
            assertIs<UiResult.Completed>(h.runtime.dispatch(UiAction.SetHostProtection(false)))
            val authorization = h.authorize()
            runCurrent()
            assertFalse(h.snapshot().hostProtected)
            assertIs<UiResult.Completed>(h.runtime.dispatch(UiAction.SetTheme(ThemeMode.Light)))
            assertIs<UiResult.Completed>(h.runtime.dispatch(UiAction.SaveProfile("允许配置", "https://allowed.example")))
            val allowed = h.runtime.state.value
            assertEquals(ThemeMode.Light, allowed.theme)
            assertEquals("允许配置", allowed.account.selected?.name)
            assertIs<UiResult.Completed>(h.runtime.dispatch(UiAction.SetHostProtection(true)))
            assertTrue(h.runtime.state.value.hostProtected)
            assertEquals("true", h.secrets.values[HOST_PROTECTION_KEY])
            assertProtected(h.runtime.dispatch(UiAction.SetHostProtection(false)))
            assertProtected(h.runtime.dispatch(UiAction.SetTheme(ThemeMode.Dark)))
            assertProtected(h.runtime.dispatch(UiAction.SaveProfile("禁止配置", "https://blocked.example")))
            assertEquals(allowed.theme, h.runtime.state.value.theme)
            assertEquals(allowed.account, h.runtime.accounts.state.value)
            assertEquals(authorization, h.runtime.media.state.value.authorization)
            assertEquals(0, h.platform.interrupts)
            assertEquals(0, h.platform.releases)
        } finally { h.close() }
    }

    @Test fun desktopHostSnapshotImmediatelyClearsOpenDialogsAndSecretsWithoutDisconnecting() = runTest {
        val h = HostProtectionFixture(this)
        try {
            h.loadProtection()
            val authorization = h.authorize()
            runCurrent()
            val hostSnapshot = h.snapshot()
            val official = LoginOfficialModal(password = "official-secret")
            val server = ServerDetailModal("home").apply { password = "server-secret" }
            val add = AddServerModal(pwd = "new-server-secret")
            val tailscale = LoginTsModal(key = "tskey-secret")
            val registration = RegistrationAccountModal("home").apply {
                draft.password = "registration-secret"; draft.inviteCode = "invite-secret"
            }
            val assist = AssistModal("peer", code = "assist-secret", key = "assist-key")
            val connect = ConnectModal(ConnectTarget("peer"), "route", "control",
                PathInfo("线路", "", "", emptyList(), false, ""))
            val dialogs = listOf(official, server, add, tailscale, registration, assist, AccountModal(), connect)
            val before = h.engine.calls.toList()
            var hidden = 0
            for (dialog in dialogs) {
                val model = DesktopModel(this, h.actions)
                model.view = DesktopView.Settings
                val parent = LoginPickModal()
                model.openModal(parent)
                model.openModal(dialog)
                dialog.onHide = { hidden++ }
                model.openPopover(DesktopPopoverKind.Account)
                model.applySnapshot(hostSnapshot)
                assertTrue(model.snapshot.hostProtected)
                assertTrue(model.modals.isEmpty())
                assertFalse(parent.visible)
                assertFalse(dialog.visible)
                assertNull(model.popover)
                assertNull(dialog.onHide)
            }
            assertEquals(dialogs.size, hidden)
            assertEquals(listOf("", "", "", "", "", "", "", ""), listOf(
                official.password, server.password, add.pwd, tailscale.key,
                registration.draft.password, registration.draft.inviteCode, assist.code, assist.key,
            ))
            runCurrent()
            assertTrue(h.dispatched.isEmpty())
            assertEquals(before, h.engine.calls)
            assertEquals(authorization, h.runtime.media.state.value.authorization)
            assertEquals(0, h.platform.interrupts)
            assertEquals(0, h.platform.releases)
        } finally { h.close() }
    }

    @Test fun phoneHostSnapshotImmediatelyClearsOpenDialogsAndSecretsWithoutDisconnecting() = runTest {
        val h = HostProtectionFixture(this)
        try {
            h.loadProtection()
            val authorization = h.authorize()
            runCurrent()
            val hostSnapshot = h.snapshot()
            val official = PhoneModal.LoginOfficial().apply { password = "official-secret" }
            val server = PhoneModal.LoginServer("home").apply { password = "server-secret" }
            val add = PhoneModal.AddServer().apply { pwd = "new-server-secret" }
            val tailscale = PhoneModal.LoginTs().apply { key = "tskey-secret" }
            val registration = PhoneModal.RegisterAccount("home").apply {
                draft.password = "registration-secret"; draft.inviteCode = "invite-secret"
            }
            val assist = PhoneModal.Assist("peer").apply { code = "assist-secret"; key = "assist-key" }
            val connect = PhoneModal.Connect("伙伴", "peer", null, DeviceMode.Control,
                ConnectPath("线路", "", SourceKind.Server, emptyList(), false, ""), "route", false)
            val dialogs = listOf(official, server, add, tailscale, registration, assist,
                PhoneModal.Settings(), PhoneModal.Account(), connect)
            val before = h.engine.calls.toList()
            for (dialog in dialogs) {
                val model = PhoneUiState(this, h.actions)
                model.push(PhoneModal.LoginPick())
                model.push(dialog)
                model.applySnapshot(hostSnapshot)
                assertTrue(model.snapshot.hostProtected)
                assertTrue(model.modals.isEmpty())
                assertNull(model.top())
            }
            assertEquals(listOf("", "", "", "", "", "", "", ""), listOf(
                official.password, server.password, add.pwd, tailscale.key,
                registration.draft.password, registration.draft.inviteCode, assist.code, assist.key,
            ))
            runCurrent()
            assertTrue(h.dispatched.isEmpty())
            assertEquals(before, h.engine.calls)
            assertEquals(authorization, h.runtime.media.state.value.authorization)
            assertEquals(0, h.platform.interrupts)
            assertEquals(0, h.platform.releases)
        } finally { h.close() }
    }

    @Test fun clientOrOptedOutHostSnapshotKeepsBothModelsEditable() = runTest {
        for (role in listOf("client", "host")) {
            val h = HostProtectionFixture(this)
            try {
                h.loadProtection()
                if (role == "host") assertIs<UiResult.Completed>(h.runtime.dispatch(UiAction.SetHostProtection(false)))
                h.authorize(role)
                runCurrent()
                val snapshot = h.snapshot()
                val desktop = DesktopModel(this, h.actions)
                val phone = PhoneUiState(this, h.actions)
                val desktopLogin = LoginOfficialModal(password = "desktop-secret")
                val phoneLogin = PhoneModal.LoginOfficial().apply { password = "phone-secret" }
                desktop.openModal(desktopLogin)
                desktop.openPopover(DesktopPopoverKind.Account)
                phone.push(phoneLogin)
                desktop.applySnapshot(snapshot)
                phone.applySnapshot(snapshot)
                assertFalse(snapshot.hostProtected)
                assertSame(desktopLogin, desktop.modals.single())
                assertTrue(desktopLogin.visible)
                assertNotNull(desktop.popover)
                assertSame(phoneLogin, phone.top())
                assertEquals("desktop-secret", desktopLogin.password)
                assertEquals("phone-secret", phoneLogin.password)
                if (role == "client") {
                    assertNotNull(desktop.session)
                    assertNotNull(phone.session)
                }
                runCurrent()
                assertTrue(h.dispatched.isEmpty())
                assertEquals(0, h.platform.interrupts)
                assertEquals(0, h.platform.releases)
            } finally { h.close() }
        }
    }

    private fun assertProtected(result: UiResult) {
        val unavailable = assertIs<UiResult.Unavailable>(result)
        assertEquals("host_protected", unavailable.code)
        assertEquals(HOST_PROTECTION_MESSAGE, unavailable.reason)
    }
}
