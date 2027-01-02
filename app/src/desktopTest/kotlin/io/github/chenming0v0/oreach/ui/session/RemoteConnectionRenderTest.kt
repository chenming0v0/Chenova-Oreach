// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.desktop.RemoteWindow
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.keymap.KeymapState
import io.github.chenming0v0.oreach.ui.phone.PhoneAssistPage
import io.github.chenming0v0.oreach.ui.phone.PhoneUiState
import io.github.chenming0v0.oreach.ui.theme.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.Image
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals

/** 仅在离屏 Skia 场景绘制，使用内存状态。指定 OREACH_CONNECTION_SCREENSHOTS 时才导出 PNG。 */
class RemoteConnectionRenderTest {
    @Composable
    private fun Frame(content: @Composable () -> Unit) {
        CompositionLocalProvider(LocalPrototypeMotion provides PrototypeMotionSettings(reduced = true, decorations = false)) {
            OreachTheme(dark = true, popupHost = false) {
                Box(Modifier.fillMaxSize().background(OreachTheme.colors.bg)) { content() }
            }
        }
    }

    private fun ComposeUiTest.capture(name: String, width: Int, height: Int) {
        val bitmap = onAllNodes(isRoot()).onFirst().captureToImage()
        assertEquals(width, bitmap.width)
        assertEquals(height, bitmap.height)
        val output = System.getenv("OREACH_CONNECTION_SCREENSHOTS")?.takeIf { it.isNotBlank() } ?: return
        val destination = File(output, "$name.png")
        destination.parentFile.mkdirs()
        Image.makeFromBitmap(bitmap.asSkiaBitmap()).use { image ->
            image.encodeToData()!!.use { destination.writeBytes(it.bytes) }
        }
    }

    @Test fun connecting() = render("desktop-connecting", 1200, 759, failed = false)
    @Test fun timeout() = render("desktop-timeout", 1200, 759, failed = true)
    @Test fun compactTimeout() = render("desktop-timeout-small", 360, 320, failed = true)

    private fun render(name: String, width: Int, height: Int, failed: Boolean) =
        runDesktopComposeUiTest(width = width, height = height) {
            val device = SavedDevice("phone", "24117RK2CC", "official")
            val error = noticeForCode("timeout").takeIf { failed }
            val snapshot = UiSnapshot(pendingConnection = UiPendingConnection(device, UiSessionMode.Control, 1L,
                submitted = true, failure = error?.message, failureCode = error?.code),
                connection = ConnectionState(phase = LinkPhase.Connecting, activity = "正在与设备建立加密连接"))
            val status = snapshot.pendingConnectionStatus()
            val info = RemoteSessionInfo(device.name, device.id, RemotePath("官方服务器", "等待实际路径", RemoteSource.OFFICIAL),
                targetPlatform = "android")
            var retries = 0
            val state = RemoteSessionState(info, RemoteSessionActions(stop = {}, minimize = {}, maximize = {}),
                RemoteRuntimeState(error = status.takeIf { failed }))
            setContent { Frame {
                RemoteWindow(state, mediaContent = { _, _ -> }, connectionStatus = status,
                    onRetry = if (failed) ({ retries++ }) else null)
            } }
            onAllNodesWithText(device.name).onLast().assertIsDisplayed()
            onNodeWithText(status).assertIsDisplayed()
            onNodeWithText(if (failed) "返回设备" else "取消连接").assertIsDisplayed()
            onNodeWithContentDescription("最小化远控窗口").assertIsEnabled()
            onNodeWithContentDescription("关闭远控窗口").assertIsEnabled()
            for (text in listOf("控制中心", "待采集", "00:00", "邀请")) onNodeWithText(text, substring = true).assertDoesNotExist()
            capture(name, width, height)
            if (failed) {
                onNodeWithText("重试").assertIsDisplayed().performClick()
                runOnIdle { assertEquals(1, retries) }
            } else onNodeWithText("重试").assertDoesNotExist()
        }

    @Test fun phoneAssistFailure() = runDesktopComposeUiTest(width = 368, height = 776) {
        val profile = ServerProfile("official", "官方服务器", "https://official.example", source = IdentitySource.Official)
        val control = ControlProfile(profile.id, profile.source, profile.url, "instance", "account", "local",
            true, 2000, 2000, 2000, 2000, emptyList())
        val ready = UiSnapshot(nowMillis = 1_000_000, account = AccountState(loaded = true, now = 1000,
            profiles = listOf(profile), controls = mapOf(profile.id to control),
            identities = listOf(LoginIdentity(profile.id, profile.source, profile.name, "用户", "account", 1))))
        val problem = noticeForCode("assistance_unavailable")
        val actions = object : UiActions {
            override val state = MutableStateFlow(ready)
            override suspend fun dispatch(action: UiAction): UiResult {
                check(action is UiAction.IssueAssistCode)
                return UiResult.Unavailable(problem.message, problem.code)
            }
        }
        setContent {
            val scope = rememberCoroutineScope()
            val state = remember { PhoneUiState(scope, actions).apply { applySnapshot(ready) } }
            Frame { PhoneAssistPage(state) }
        }
        val toggle = onNodeWithContentDescription("允许他人远程协助")
        toggle.performClick()
        onNodeWithText(problem.message).assertIsDisplayed()
        toggle.assertIsOff().assertIsEnabled()
        onNodeWithText("重新开启").assertIsDisplayed()
        onNodeWithText("复制并分享").assertDoesNotExist()
        capture("phone-assist-failed", 368, 776)
    }

    @Test fun phoneConnectingHidesWatchOnlyAndStats() = renderPhoneState("phone-connecting", failed = false)
    @Test fun phoneTimeoutHidesWatchOnlyAndStats() = renderPhoneState("phone-timeout", failed = true)

    private fun renderPhoneState(name: String, failed: Boolean) = runDesktopComposeUiTest(width = 840, height = 390) {
        val device = SavedDevice("win", "HEI1491", "official")
        val error = noticeForCode("timeout").takeIf { failed }
        val snapshot = UiSnapshot(pendingConnection = UiPendingConnection(device, UiSessionMode.Control, 1L,
            submitted = true, failure = error?.message, failureCode = error?.code),
            connection = ConnectionState(phase = LinkPhase.Connecting, activity = "正在与设备建立加密连接"))
        val status = snapshot.pendingConnectionStatus()
        val info = RemoteSessionInfo(device.name, device.id, RemotePath("官方服务器", "等待实际路径", RemoteSource.OFFICIAL),
            targetPlatform = "windows")
        val state = RemoteSessionState(info, RemoteSessionActions(stop = {}), RemoteRuntimeState())
        setContent { Frame {
            PhoneRemoteScreen(state, remember { KeymapState(sessionOnly = true) },
                mediaContent = { modifier, _ -> RemoteConnectionProgress(info.name, status, modifier, failed, {}) })
        } }
        onNodeWithText(status).assertIsDisplayed()
        onNodeWithText(if (failed) "返回设备" else "取消连接").assertIsDisplayed()
        for (text in listOf("仅观看 · 不会操作对方", "待采集", "虚拟输入当前不可用")) {
            onNodeWithText(text, substring = true).assertDoesNotExist()
        }
        capture(name, 840, 390)
    }

    @Test fun phoneActiveViewOnlyShowsWatchOnlyBadge() = runDesktopComposeUiTest(width = 840, height = 390) {
        val info = RemoteSessionInfo("HEI1491", "win", RemotePath("官方服务器", "直连", RemoteSource.OFFICIAL),
            targetPlatform = "windows")
        val state = RemoteSessionState(info, RemoteSessionActions(stop = {}),
            RemoteRuntimeState(active = true, watchOnly = true))
        setContent { Frame {
            PhoneRemoteScreen(state, remember { KeymapState(sessionOnly = true) },
                mediaContent = { modifier, _ -> Box(modifier) })
        } }
        onNodeWithText("仅观看 · 不会操作对方").assertIsDisplayed()
    }
}
