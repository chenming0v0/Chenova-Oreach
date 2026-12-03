// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.auth

import androidx.compose.runtime.*
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import io.github.chenming0v0.oreach.domain.TailscaleState
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.phone.*
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*

class TailscaleLoginUiTest {
    @get:Rule val compose = createComposeRule()
    private val link = "https://login.tailscale.com/a/test"

    @Test fun phoneWaitingPageRendersBeforeAuthorizationLinkArrives() {
        val modal = PhoneModal.LoginTs().apply { waiting = true; pending = true }
        compose.setContent {
            val state = rememberPhoneState()
            CompositionLocalProvider(LocalPhoneModal provides PhoneModalContext(state, modal)) {
                OreachTheme { LoginTsModal(state, modal) }
            }
        }
        compose.onNodeWithText("正在获取授权地址…").assertExists()
    }

    @Test fun browserFailureKeepsLinkCopyRetryAndLoginCompletionAvailable() {
        browserFlow(fail = true)
    }

    @Test fun silentBrowserSuccessStillOffersCopyAndManualRetry() {
        browserFlow(fail = false)
    }

    private fun browserFlow(fail: Boolean) {
        val modal = PhoneModal.LoginTs().apply { waiting = true }
        var calls = 0
        var copied: AnnotatedString? = null
        lateinit var state: PhoneUiState
        val uri = object : UriHandler {
            override fun openUri(uri: String) { calls++; if (fail) error("browser unavailable") }
        }
        val clipboard = object : ClipboardManager {
            override fun getText() = copied
            override fun setText(annotatedString: AnnotatedString) { copied = annotatedString }
        }
        compose.setContent {
            state = rememberPhoneState(UiSnapshot(preview = true, tailscale = TailscaleState(loginUrl = link)))
            CompositionLocalProvider(LocalUriHandler provides uri, LocalClipboardManager provides clipboard,
                LocalPhoneModal provides PhoneModalContext(state, modal)) {
                OreachTheme { LoginTsModal(state, modal) }
            }
        }
        compose.onNodeWithText("复制授权链接").performClick()
        compose.runOnIdle { assertEquals(link, copied?.text); assertEquals(1, calls) }
        compose.onNodeWithText("重新打开授权页").performClick()
        compose.runOnIdle {
            assertEquals(2, calls)
            assertNull(modal.error)
            state.modals.add(modal)
            state.applySnapshot(UiSnapshot(tailscale = TailscaleState(loggedIn = true)))
        }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(modal.closing) }
    }

    @Test fun settingsCanEnableRecordingAndExportRetainedLogs() {
        val diagnostics = object : UiDiagnostics {
            override val state = MutableStateFlow(UiDiagnosticsState())
            var exports = 0
            override fun setEnabled(enabled: Boolean) { state.value = UiDiagnosticsState(enabled, hasLogs = true) }
            override fun export() { exports++ }
            override fun record(event: String) = Unit
        }
        compose.setContent {
            CompositionLocalProvider(LocalUiDiagnostics provides diagnostics) {
                OreachTheme { androidx.compose.foundation.layout.Column { DiagnosticSettings() } }
            }
        }
        compose.onNodeWithText("导出诊断日志").assertIsNotEnabled()
        compose.onNodeWithContentDescription("记录诊断日志").performClick()
        compose.runOnIdle { assertTrue(diagnostics.state.value.enabled) }
        compose.onNodeWithText("导出诊断日志").performClick()
        compose.runOnIdle { assertEquals(1, diagnostics.exports); diagnostics.setEnabled(false) }
        compose.onNodeWithText("导出诊断日志").assertIsEnabled()
    }

    @Composable private fun rememberPhoneState(snapshot: UiSnapshot = UiSnapshot(preview = true)): PhoneUiState {
        val scope = rememberCoroutineScope()
        return remember { PhoneUiState(scope, preview = snapshot) }
    }
}
