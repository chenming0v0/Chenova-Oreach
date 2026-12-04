// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.ui.desktop

import io.github.chenming0v0.oreach.domain.ThemeMode
import io.github.chenming0v0.oreach.ui.integration.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class DesktopSystemSettingsTest {
    private class Port : DesktopSystemSettingsPort {
        val calls = mutableListOf<Pair<DesktopSystemSetting, Boolean>>()
        var readValue: suspend (DesktopSystemSetting) -> DesktopSettingValue = { DesktopSettingValue(enabled = false) }
        var setValue: suspend (DesktopSystemSetting, Boolean) -> DesktopSettingValue = { _, enabled -> DesktopSettingValue(enabled = enabled) }
        override suspend fun read(setting: DesktopSystemSetting) = readValue(setting)
        override suspend fun set(setting: DesktopSystemSetting, enabled: Boolean): DesktopSettingValue {
            calls += setting to enabled
            return setValue(setting, enabled)
        }
    }

    @Test fun defaultPortAndPreviewStayUnavailable() = runTest {
        val model = DesktopModel(this, preview = UiSnapshot(preview = true))
        model.systemSettings.refreshAll()
        runCurrent()
        DesktopSystemSetting.entries.forEach {
            assertNotNull(model.systemSettings[it].value.unavailableReason)
            assertNull(model.systemSettings[it].value.enabled)
            assertNull(model.systemSettings.set(it, true))
        }
        assertFalse(model.prefs.autostart)
        assertFalse(model.prefs.nosleep)
    }

    @Test fun initialReadShowsBusyUntilActualPlatformValueArrives() = runTest {
        val reply = CompletableDeferred<DesktopSettingValue>()
        val port = Port().apply { readValue = { reply.await() } }
        val model = DesktopModel(this, systemSettingsPort = port)
        model.systemSettings.refresh(DesktopSystemSetting.AutoStart)
        assertTrue(model.systemSettings.autoStart.busy)
        assertNull(model.systemSettings.autoStart.value.enabled)
        runCurrent()
        reply.complete(DesktopSettingValue(enabled = true))
        runCurrent()
        assertTrue(model.prefs.autostart)
        assertFalse(model.systemSettings.autoStart.busy)
    }

    @Test fun writesKeepOldValueRejectDuplicateAndRecoverFromActualFailure() = runTest {
        val port = Port()
        val state = DesktopSystemSettingsState(this, port)
        val key = DesktopSystemSetting.PreventSleep
        state.refresh(key)
        runCurrent()
        val reply = CompletableDeferred<DesktopSettingValue>()
        port.setValue = { _, _ -> reply.await() }
        state.set(key, true)
        assertTrue(state[key].busy)
        assertEquals(false, state[key].value.enabled)
        assertNull(state.set(key, true))
        runCurrent()
        assertEquals(listOf(key to true), port.calls)
        reply.complete(DesktopSettingValue(enabled = false, error = "系统拒绝请求"))
        runCurrent()
        assertFalse(state[key].busy)
        assertEquals(false, state[key].value.enabled)
        assertEquals("系统拒绝请求", state[key].value.error)
        port.setValue = { _, value -> DesktopSettingValue(enabled = value) }
        state.set(key, true)
        runCurrent()
        assertEquals(true, state[key].value.enabled)
        assertNull(state[key].value.error)
    }

    @Test fun returnedStateOverridesRequestedIntentAndRefreshDetectsExternalChange() = runTest {
        val port = Port()
        val model = DesktopModel(this, systemSettingsPort = port)
        model.systemSettings.refreshAll()
        runCurrent()
        port.setValue = { _, _ -> DesktopSettingValue(enabled = false, error = "写入核验失败") }
        model.prefs = model.prefs.copy(autostart = true)
        runCurrent()
        assertFalse(model.prefs.autostart)
        port.readValue = { DesktopSettingValue(enabled = true) }
        model.systemSettings.refresh(DesktopSystemSetting.AutoStart)
        runCurrent()
        assertTrue(model.prefs.autostart)
        assertNull(model.systemSettings.autoStart.value.error)
    }

    @Test fun exceptionAndCancellationAllowRefreshWithoutInventingAnActualState() = runTest {
        val port = Port().apply { readValue = { error("读取失败") } }
        val state = DesktopSystemSettingsState(this, port)
        val key = DesktopSystemSetting.AutoStart
        state.refresh(key)
        runCurrent()
        assertEquals("读取失败", state[key].value.error)
        assertNull(state[key].value.enabled)
        port.readValue = { CompletableDeferred<DesktopSettingValue>().await() }
        val pending = state.refresh(key)!!
        runCurrent()
        pending.cancel()
        runCurrent()
        assertFalse(state[key].busy)
        assertNotNull(state[key].value.error)
        port.readValue = { DesktopSettingValue(enabled = false) }
        state.refresh(key)
        runCurrent()
        assertNull(state[key].value.error)
        assertEquals(false, state[key].value.enabled)
    }

    @Test fun cancelledScopeDoesNotLeaveAnUndispatchedRequestBusy() = runTest {
        val job = Job().apply { cancel() }
        val port = Port().apply { readValue = { fail("已取消的页面不得调用平台") } }
        val state = DesktopSystemSettingsState(CoroutineScope(coroutineContext + job), port)
        state.refresh(DesktopSystemSetting.AutoStart)
        assertFalse(state.autoStart.busy)
        assertNotNull(state.autoStart.value.error)
        assertNull(state.autoStart.value.enabled)
    }

    @Test fun platformSettingWaitDoesNotBlockBusinessActionsOrOtherSetting() = runTest {
        val pending = CompletableDeferred<DesktopSettingValue>()
        val port = Port().apply {
            readValue = { if (it == DesktopSystemSetting.PreventSleep) pending.await() else DesktopSettingValue(enabled = true) }
        }
        val calls = mutableListOf<UiAction>()
        val actions = object : UiActions {
            override val state = MutableStateFlow(UiSnapshot())
            override suspend fun dispatch(action: UiAction): UiResult { calls += action; return UiResult.Completed("完成") }
        }
        val model = DesktopModel(this, actions, systemSettingsPort = port)
        model.systemSettings.refreshAll()
        model.perform(UiAction.SetTheme(ThemeMode.Light))
        runCurrent()
        assertEquals(listOf<UiAction>(UiAction.SetTheme(ThemeMode.Light)), calls)
        assertTrue(model.prefs.autostart)
        assertTrue(model.systemSettings.preventSleep.busy)
        pending.complete(DesktopSettingValue(enabled = false, error = "防休眠恢复失败"))
        runCurrent()
        assertFalse(model.systemSettings.preventSleep.busy)
    }
}
