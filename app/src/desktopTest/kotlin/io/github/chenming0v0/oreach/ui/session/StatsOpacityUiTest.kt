// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import io.github.chenming0v0.oreach.ui.desktop.RemoteWindow
import io.github.chenming0v0.oreach.ui.keymap.KeymapState
import io.github.chenming0v0.oreach.ui.theme.LocalPrototypeMotion
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.theme.PrototypeMotionSettings
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test

class StatsOpacityUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun phoneDisplaySliderFadesAndRestoresStats() = checkSlider(phone = true)
    @Test fun desktopWindowSliderFadesAndRestoresStats() = checkSlider(phone = false)

    private fun checkSlider(phone: Boolean) {
        val saved = mutableListOf<Int>()
        val state = RemoteSessionState(
            RemoteSessionInfo("主机", path = RemotePath("直连", "直连", RemoteSource.SERVER)),
            RemoteSessionActions(stop = {}), RemoteRuntimeState(active = true, watchOnly = true),
            RemoteStatistics(framesPerSecond = 60f), saveStatsOpacity = saved::add,
        )
        compose.setContent {
            CompositionLocalProvider(LocalPrototypeMotion provides PrototypeMotionSettings(reduced = true)) {
                OreachTheme(dark = false, popupHost = false) {
                    val media: @Composable (Modifier, RemoteSurfaceOptions) -> Unit = { modifier, _ ->
                        Box(modifier.background(Color(0xFF446688)))
                    }
                    if (phone) PhoneRemoteScreen(state, remember { KeymapState() }, media)
                    else RemoteWindow(state, media)
                }
            }
        }
        compose.onNodeWithText(if (phone) "操作" else "控制中心").performClick()
        val menu = compose.onNodeWithText(if (phone) "显示" else "窗口")
        if (phone) menu.performScrollTo()
        menu.performClick()
        val slider = compose.onNodeWithContentDescription("FPS 统计不透明度")
        slider.assertRangeInfoEquals(ProgressBarRangeInfo(if (phone) 80f else 100f, 0f..100f))
        val stats = compose.onNodeWithText("60.0 fps", substring = true)
        fun pixelsAt(percent: Int): PixelMap {
            slider.performSemanticsAction(SemanticsActions.SetProgress) { it(percent.toFloat()) }
            return stats.captureToImage().toPixelMap()
        }
        val hidden = pixelsAt(0)
        if (phone) slider.performTouchInput { down(centerLeft); moveTo(center) }
        else slider.performMouseInput { moveTo(centerLeft); press(); moveTo(center) }
        val half = stats.captureToImage().toPixelMap()
        assertEquals(listOf(0), saved)
        if (phone) slider.performTouchInput { up() } else slider.performMouseInput { release() }
        val full = pixelsAt(100)
        val fullContrast = contrast(hidden, full)
        assertTrue(fullContrast > 1f)
        assertTrue(contrast(hidden, half) / fullContrast in 0.45f..0.55f)
        assertEquals(listOf(0, 50, 100), saved)
    }

    private fun contrast(a: PixelMap, b: PixelMap): Float {
        var total = 0f
        for (y in 0 until a.height) for (x in 0 until a.width) total += abs(a[x, y].red - b[x, y].red)
        return total
    }
}
