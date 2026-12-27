// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.IntOffset
import io.github.chenming0v0.oreach.ui.keymap.KeymapState
import io.github.chenming0v0.oreach.ui.theme.LocalPrototypeMotion
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.theme.PrototypeMotionSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class PhoneVideoOverlayTest {
    @Test fun keyboardOverlaysTheStageAndOnlyInterceptsTouchesInsideThePanel() = runDesktopComposeUiTest(width = 1280, height = 576) {
        val state = RemoteSessionState(
            RemoteSessionInfo("主机", path = RemotePath("本地", "直连", RemoteSource.SERVER)),
            RemoteSessionActions(stop = {}, input = {}, directImeAvailable = true),
            RemoteRuntimeState(active = true, watchOnly = false),
        )
        var stageTaps = 0
        var centerOffset = 0f
        setContent {
            CompositionLocalProvider(LocalPrototypeMotion provides PrototypeMotionSettings(reduced = true)) {
                OreachTheme(dark = true, popupHost = false) {
                    PhoneRemoteScreen(state, remember { KeymapState() }, mediaContent = { modifier, options ->
                        SideEffect { centerOffset = options.fitCenterOffsetPx }
                        Box(modifier.testTag("media").pointerInput(options.nativePointerEnabled) {
                            if (options.nativePointerEnabled) detectTapGestures { stageTaps++ }
                        })
                    })
                }
            }
        }
        val media = onNodeWithTag("media")
        val bounds = media.fetchSemanticsNode().boundsInRoot
        val initialOffset = centerOffset
        assertTrue(initialOffset < 0f)
        onNodeWithText("键盘").performClick()
        val close = onNodeWithContentDescription("收起键盘")
        for ((index, tab) in state.phoneKeyboardTabs.withIndex()) {
            onNodeWithText(tab.label).performClick()
            val tabs = close.fetchSemanticsNode().boundsInRoot
            assertEquals(bounds, media.fetchSemanticsNode().boundsInRoot)
            assertEquals(initialOffset, centerOffset)
            media.performTouchInput {
                click(Offset(8f, tabs.center.y))
                click(Offset(bounds.center.x, tabs.top / 2f))
            }
            runOnIdle { assertEquals(index + 1, stageTaps) }
        }
        close.performClick()
        onNodeWithText("键盘").assertExists()
        assertEquals(bounds, media.fetchSemanticsNode().boundsInRoot)
        assertEquals(initialOffset, centerOffset)
    }

    @Test fun statsStayAtTheScreenCornerWhileTheRailChangesTheFitCenter() = runDesktopComposeUiTest(width = 1280, height = 576) {
        val requests = mutableListOf<Boolean>()
        lateinit var state: RemoteSessionState
        val actions = RemoteSessionActions(stop = {}, setFullscreen = { enabled ->
            requests += enabled
            state.update(state.info, state.runtime.copy(fullscreen = enabled), state.statistics)
        })
        state = RemoteSessionState(
            RemoteSessionInfo("主机", path = RemotePath("Tailscale", "直连", RemoteSource.SERVER)),
            actions, RemoteRuntimeState(active = true), RemoteStatistics(framesPerSecond = 60f),
        )
        var insets by mutableStateOf(PhoneOverlayInsets(leftGutterPx = 128))
        var offsetPx = Float.NaN
        setContent {
            CompositionLocalProvider(LocalPrototypeMotion provides PrototypeMotionSettings(reduced = true)) {
                OreachTheme(dark = true, popupHost = false) {
                    PhoneRemoteScreen(state, remember { KeymapState() }, mediaContent = { modifier, options ->
                        val current = insets
                        SideEffect {
                            options.onOverlayInsetsChanged?.invoke(current)
                            offsetPx = options.fitCenterOffsetPx
                        }
                        Box(modifier.testTag("media").background(Color.Gray))
                    })
                }
            }
        }
        val media = onNodeWithTag("media")
        val stats = onNodeWithText("60.0 fps", substring = true)
        val surface = media.fetchSemanticsNode().boundsInRoot
        assertEquals(1280f, surface.width)
        assertEquals(576f, surface.height)
        val corner = stats.fetchSemanticsNode().boundsInRoot
        // 原型 remote.css 的 .ps-stats 固定距屏幕左上各 26px；不随视频黑边或工具栏移动。
        assertEquals(26f, corner.left)
        assertEquals(26f, corner.top)
        val railWidth = onNodeWithText("操作").fetchSemanticsNode().boundsInRoot.width
        assertEquals(-railWidth / 2f, offsetPx, 0f)
        onNodeWithText("操作").performClick()
        assertEquals(corner, stats.fetchSemanticsNode().boundsInRoot)
        runOnIdle { state.closePanel(); state.hideBar = HideBarMode.ALL; insets = PhoneOverlayInsets() }
        assertEquals(corner, stats.fetchSemanticsNode().boundsInRoot)
        assertEquals(0f, offsetPx, 0f)
        runOnIdle { insets = PhoneOverlayInsets(IntOffset(48, 8), leftGutterPx = 200) }
        val safeCorner = stats.fetchSemanticsNode().boundsInRoot
        assertEquals(corner.left + 48, safeCorner.left)
        assertEquals(corner.top + 8, safeCorner.top)
        runOnIdle { state.hideBar = HideBarMode.KEYMAP }
        onNodeWithText("操作").performClick()
        onNodeWithText("全屏窗口").performScrollTo().performClick()
        onNodeWithText("操作").assertDoesNotExist()
        stats.assertDoesNotExist()
        assertEquals(surface, media.fetchSemanticsNode().boundsInRoot)
        assertEquals(0f, offsetPx, 0f)
        onNodeWithContentDescription("显示工具条").performClick()
        onNodeWithText("操作").assertExists()
        assertEquals(safeCorner, stats.fetchSemanticsNode().boundsInRoot)
        assertEquals(-railWidth / 2f, offsetPx, 0f)
        assertEquals(listOf(true, false), requests)
        runOnIdle { state.update(state.info, state.runtime.copy(pictureInPicture = true), state.statistics) }
        stats.assertDoesNotExist()
        assertEquals(surface, media.fetchSemanticsNode().boundsInRoot)
        assertEquals(0f, offsetPx, 0f)
    }
}
