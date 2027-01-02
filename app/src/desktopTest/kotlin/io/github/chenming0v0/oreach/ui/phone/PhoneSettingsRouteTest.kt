// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.github.chenming0v0.oreach.domain.ThemeMode
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.Image
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Real PhoneShell route, drawn by offscreen Skia; no runtime, Window, accounts or disk preferences. */
class PhoneSettingsRouteTest {
    private class RecordingActions : UiActions {
        override val state = MutableStateFlow(UiSnapshot(
            hostProtection = HostProtectionState(enabled = false, loaded = true),
        ))
        val calls = mutableListOf<UiAction>()
        override suspend fun dispatch(action: UiAction): UiResult {
            calls += action
            state.value = when (action) {
                is UiAction.SetTheme -> state.value.copy(theme = action.mode)
                is UiAction.SetHostProtection -> state.value.copy(hostProtection = state.value.hostProtection.copy(enabled = action.enabled))
                else -> return UiResult.Unavailable("未提供该测试操作")
            }
            return UiResult.Completed("ok")
        }
    }

    private class RecordingDiagnostics : UiDiagnostics {
        override val state = MutableStateFlow(UiDiagnosticsState(enabled = false, hasLogs = true))
        val toggleCalls = mutableListOf<Boolean>()
        var exports = 0
        override fun setEnabled(enabled: Boolean) {
            toggleCalls += enabled
            state.value = state.value.copy(enabled = enabled)
        }
        override fun export() { exports++ }
        override fun record(event: String) = Unit
    }

    // Same opt-in export mechanism as RemoteConnectionRenderTest: full, unmodified root only.
    private fun ComposeUiTest.captureSettings(name: String) {
        val directory = System.getenv("OREACH_CONNECTION_SCREENSHOTS")?.takeIf { it.isNotBlank() } ?: return
        val bitmap = onAllNodes(isRoot()).onFirst().captureToImage()
        assertEquals(390, bitmap.width)
        assertEquals(844, bitmap.height)
        val output = File(directory, "$name.png")
        output.parentFile.mkdirs()
        Image.makeFromBitmap(bitmap.asSkiaBitmap()).use { image ->
            image.encodeToData()!!.use { output.writeBytes(it.bytes) }
        }
        assertTrue(output.length() > 0)
    }

    @Test fun settingsIsFullPageWithFourGroupsAndWorkingNavigation() = runDesktopComposeUiTest(width = 390, height = 844) {
        val actions = RecordingActions()
        val diagnostics = RecordingDiagnostics()
        val back = PhoneBackController()
        lateinit var state: PhoneUiState
        setContent {
            val scope = rememberCoroutineScope()
            state = remember { PhoneUiState(scope, actions).apply { applySnapshot(actions.state.value) } }
            CompositionLocalProvider(
                LocalUiDiagnostics provides diagnostics,
                LocalPrototypeMotion provides PrototypeMotionSettings(reduced = true, decorations = false),
            ) {
                OreachTheme(dark = state.dark, popupHost = false) { PhoneShell(state, back = back) }
            }
        }

        // Enter through the actual bottom-tab and Mine-page row, never push Settings directly.
        onNodeWithText("我的").performClick()
        onNodeWithText("设置").performScrollTo().performClick()
        onNodeWithText("设置").assertIsDisplayed()
        onNodeWithContentDescription("返回").assertIsDisplayed()
        onNodeWithText("关闭").assertDoesNotExist()
        onNode(isDialog()).assertDoesNotExist()
        onNodeWithContentDescription("底部导航").assertDoesNotExist()
        captureSettings("phone-settings-dark-390x844")

        onNodeWithText("浅色").performClick()
        runOnIdle { assertEquals(ThemeMode.Light, state.snapshot.theme) }
        captureSettings("phone-settings-light-390x844")
        onNodeWithText("深色").performClick()
        runOnIdle {
            assertEquals(listOf<UiAction>(UiAction.SetTheme(ThemeMode.Light), UiAction.SetTheme(ThemeMode.Dark)), actions.calls)
            assertEquals(ThemeMode.Dark, state.snapshot.theme)
        }

        // Group 1: appearance and the real identity-picker child route.
        onNodeWithText("外观").assertExists()
        onNodeWithText("「我的」页显示").performClick()
        onNodeWithText("登录多个身份时，选择头部显示哪一个").assertIsDisplayed()
        onNodeWithText("确定").performClick()
        onNodeWithText("关闭").assertDoesNotExist()

        // Group 2: protection is persisted via UiAction, unavailable startup is not a fake switch.
        val protection = onNodeWithContentDescription("被控时保护应用配置")
        protection.performScrollTo().assertIsOff().performClick().assertIsOn()
        runOnIdle { assertEquals(UiAction.SetHostProtection(true), actions.calls.last()) }
        onNodeWithText("特权管理").assertExists().assertIsNotEnabled()
        onNodeWithText("开机自启").assertExists()
        onAllNodesWithText("当前不可用").onFirst().assertExists()

        // Group 3: actual diagnostics contract callbacks, not an unconditional success toast.
        val diagnosticsSwitch = onNodeWithContentDescription("记录诊断日志")
        diagnosticsSwitch.performScrollTo().assertIsOff().performClick().assertIsOn()
        runOnIdle { assertEquals(listOf(true), diagnostics.toggleCalls) }
        onNodeWithText("导出诊断日志").performScrollTo().assertIsEnabled().performClick()
        runOnIdle { assertEquals(1, diagnostics.exports) }

        // Group 4: information plus license child; system back restores the scrolled Settings page.
        onNodeWithText("线路测速").assertExists()
        onNodeWithText("版本").assertExists()
        val licenseRow = onNodeWithText("开源与许可").performScrollTo()
        val licenseTop = licenseRow.fetchSemanticsNode().boundsInRoot.top
        licenseRow.performClick()
        onNodeWithText("MoFo-Remote / 辰夕易达").assertIsDisplayed()
        runOnIdle { assertTrue(back.handler?.invoke() == true) }
        onNodeWithText("设置").assertIsDisplayed()
        assertEquals(licenseTop, onNodeWithText("开源与许可").fetchSemanticsNode().boundsInRoot.top)
        onNodeWithText("开源与许可").assertIsDisplayed()
        onNodeWithText("关闭").assertDoesNotExist()

        onNodeWithContentDescription("返回").performClick()
        onNodeWithText("设置").assertIsDisplayed() // Mine's entry is restored.
        onNodeWithContentDescription("底部导航").assertIsDisplayed()
        onNodeWithContentDescription("返回").assertDoesNotExist()
        runOnIdle { assertNull(state.top()) }
    }

    @Test fun diagnosticsExportRequiresLogsAndDoesNotRepeatWhileBusy() = runDesktopComposeUiTest(width = 390, height = 844) {
        val diagnostics = RecordingDiagnostics().apply {
            state.value = UiDiagnosticsState(message = "尚无可导出日志")
        }
        setContent {
            val scope = rememberCoroutineScope()
            val state = remember { PhoneUiState(scope) }
            CompositionLocalProvider(
                LocalUiDiagnostics provides diagnostics,
                LocalPrototypeMotion provides PrototypeMotionSettings(reduced = true, decorations = false),
            ) {
                OreachTheme(dark = state.dark, popupHost = false) { PhoneShell(state) }
            }
        }
        onNodeWithText("我的").performClick()
        onNodeWithText("设置").performScrollTo().performClick()
        onNodeWithText("导出诊断日志").performScrollTo().assertIsNotEnabled()
        onNodeWithText("尚无可导出日志").assertExists()

        runOnIdle {
            diagnostics.state.value = UiDiagnosticsState(hasLogs = true, exporting = true, message = "导出处理中")
        }
        onNodeWithText("导出诊断日志").assertIsNotEnabled()
        onNodeWithText("正在导出…").assertExists()
        onNodeWithText("导出处理中").assertExists()
        runOnIdle { assertEquals(0, diagnostics.exports) }

        runOnIdle {
            diagnostics.state.value = UiDiagnosticsState(hasLogs = true, message = "上次导出失败")
        }
        onNodeWithText("上次导出失败").assertExists()
        onNodeWithText("导出诊断日志").assertIsEnabled().performClick()
        runOnIdle { assertEquals(1, diagnostics.exports) }
    }
}
