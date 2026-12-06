// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoViewportTransformTest {
    @Test fun fitKeepsHeightAndCentersBetweenTheLeftEdgeAndRail() {
        val view = VideoViewportTransform()
        view.configure(1280, 576, 1920, 1080, centerX = 604f, fitToHeight = true)
        assertEquals(Rect(92f, 0f, 1116f, 576f), view.base)

        // 画面比操作区宽 184 像素，两侧各展开 92 像素。
        view.configure(960, 576, 1920, 1080, centerX = 420f, fitToHeight = true)
        assertEquals(Rect(-92f, 0f, 932f, 576f), view.base)
        view.configure(960, 576, 1920, 1080)
        assertEquals(Rect(0f, 18f, 960f, 558f), view.base)
    }

    @Test fun eitherZoomedEdgeCanReachTheUsableCenterAndResetRestoresFit() {
        val view = VideoViewportTransform()
        view.configure(1280, 576, 1920, 1080, centerX = 604f, fitToHeight = true)
        val anchor = requireNotNull(view.beginPinch(700f, 288f, 800f, 288f))
        val sourceX = (750f - view.base.left) / view.base.width
        view.updatePinch(anchor, 650f, 288f, 850f, 288f)
        val zoomed = view.displayRect()
        assertEquals(sourceX, (750f - zoomed.left) / zoomed.width, 0.0001f)

        view.updatePinch(anchor, -4000f, 288f, -3800f, 288f)
        assertEquals(604f, view.displayRect().right, 0f)
        view.updatePinch(anchor, 3800f, 288f, 4000f, 288f)
        assertEquals(604f, view.displayRect().left, 0f)
        view.updatePinch(anchor, 700f, 288f, 800f, 288f)
        assertEquals(view.base, view.displayRect())
    }

    @Test fun hidingTheRailPreservesAnExistingZoomAndPan() {
        val view = VideoViewportTransform()
        view.configure(1280, 576, 1920, 1080, centerX = 604f, fitToHeight = true)
        val anchor = requireNotNull(view.beginPinch(500f, 240f, 600f, 240f))
        view.updatePinch(anchor, 250f, 240f, 450f, 240f)
        val before = view.displayRect()
        assertTrue(view.configure(1280, 576, 1920, 1080))
        assertEquals(before, view.displayRect())
        assertEquals(2f, view.zoom, 0f)
        view.reset()
        assertEquals(640f, view.displayRect().center.x, 0f)
    }
}
