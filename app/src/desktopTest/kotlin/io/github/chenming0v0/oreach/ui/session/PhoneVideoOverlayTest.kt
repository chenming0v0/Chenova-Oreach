// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.IntRect
import io.github.chenming0v0.oreach.ui.keymap.KeymapState
import io.github.chenming0v0.oreach.ui.theme.LocalPrototypeMotion
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.theme.PrototypeMotionSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class PhoneVideoOverlayTest {
    @Test fun statsFollowTheVideoWithoutReservingSidebarSpace() = runDesktopComposeUiTest(width = 1280, height = 576) {
        val state = RemoteSessionState(
            RemoteSessionInfo("主机", path = RemotePath("Tailscale", "直连", RemoteSource.SERVER)),
            RemoteSessionActions(stop = {}), RemoteRuntimeState(active = true), RemoteStatistics(framesPerSecond = 60f),
        )
        // 1280 × 576 的手机上等比显示 16:9 视频，左右各有 128 像素黑边。
        var video by mutableStateOf(IntRect(128, 0, 1152, 576))
        setContent {
            CompositionLocalProvider(LocalPrototypeMotion provides PrototypeMotionSettings(reduced = true)) {
                OreachTheme(dark = true, popupHost = false) {
                    PhoneRemoteScreen(state, remember { KeymapState() }, mediaContent = { modifier, options ->
                        val displayed = video
                        SideEffect { options.onVideoBoundsChanged?.invoke(displayed) }
                        Box(modifier.testTag("media").background(Color.Gray))
                    })
                }
            }
        }
        val media = onNodeWithTag("media")
        val stats = onNodeWithText("60.0 fps", substring = true)
        fun checkMediaAndOverlay() {
            val surface = media.fetchSemanticsNode().boundsInRoot
            assertEquals(1280f, surface.width)
            assertEquals(576f, surface.height)
            assertEquals(0f, surface.left)
            val overlay = stats.fetchSemanticsNode().boundsInRoot
            assertTrue(overlay.left in video.left.toFloat()..(video.left + 40f), "$overlay over $video")
            assertTrue(overlay.top in video.top.toFloat()..(video.top + 40f), "$overlay over $video")
            assertTrue(overlay.right <= video.right && overlay.bottom <= video.bottom)
        }
        checkMediaAndOverlay()
        onNodeWithText("操作").performClick()
        checkMediaAndOverlay()
        runOnIdle { state.closePanel(); state.hideBar = HideBarMode.ALL; video = IntRect(0, 32, 1280, 544) }
        checkMediaAndOverlay()
        runOnIdle { state.update(state.info, state.runtime.copy(fullscreen = true), state.statistics) }
        stats.assertDoesNotExist()
        assertEquals(1280f, media.fetchSemanticsNode().boundsInRoot.width)
        runOnIdle { state.update(state.info, state.runtime.copy(fullscreen = false, pictureInPicture = true), state.statistics) }
        stats.assertDoesNotExist()
        assertEquals(1280f, media.fetchSemanticsNode().boundsInRoot.width)
    }
}
