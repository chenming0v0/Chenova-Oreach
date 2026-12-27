// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import androidx.compose.ui.geometry.Rect
import io.github.chenming0v0.oreach.ui.session.RemoteDisplayMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    @Test fun allFourZoomedEdgesCanReachTheUsableCenter() {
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
        view.updatePinch(anchor, 650f, -4000f, 850f, -4000f)
        assertEquals(288f, view.displayRect().bottom, 0f)
        view.updatePinch(anchor, 650f, 4000f, 850f, 4000f)
        assertEquals(288f, view.displayRect().top, 0f)
        assertNull(view.beginRebound())
    }

    @Test fun minimumPinchReboundsToTheOpeningFrameInEveryDisplayMode() {
        for (mode in RemoteDisplayMode.entries) {
            val view = VideoViewportTransform().apply { this.mode = mode }
            view.configure(1280, 576, 1920, 1080, centerX = 604f, fitToHeight = true)
            val opening = view.displayRect()
            assertNull(view.beginRebound())
            val anchor = requireNotNull(view.beginPinch(600f, 250f, 800f, 250f))
            view.updatePinch(anchor, 500f, 300f, 900f, 300f)
            assertNull(view.beginRebound())
            view.updatePinch(anchor, 680f, 220f, 720f, 220f)
            assertEquals(0.85f, view.zoom, 0f)
            val start = requireNotNull(view.beginRebound())
            assertTrue(start.panX != 0f && start.panY != 0f)
            view.updateRebound(start, 0.5f)
            assertEquals(0.925f, view.zoom, 0.0001f)
            assertEquals(start.panX / 2f, view.panX, 0f)
            assertEquals(start.panY / 2f, view.panY, 0f)
            view.updateRebound(start, 1f)
            assertEquals(opening, view.displayRect())
            assertNull(view.beginRebound())
        }
    }

    @Test fun reachingTheOpeningScaleWithPanAlsoRebounds() {
        val view = VideoViewportTransform()
        view.configure(1000, 600, 1280, 720)
        val anchor = requireNotNull(view.beginPinch(400f, 300f, 600f, 300f))
        view.updatePinch(anchor, 300f, 300f, 700f, 300f)
        view.updatePinch(anchor, 450f, 350f, 650f, 350f)
        assertEquals(1f, view.zoom, 0f)
        assertEquals(50f, view.panX, 0f)
        assertEquals(50f, view.panY, 0f)
        view.updateRebound(requireNotNull(view.beginRebound()), 1f)
        assertEquals(view.base, view.displayRect())
    }

    @Test fun changingTheRailOrScreenDuringMinimumPinchRestoresTheNewBase() {
        val view = VideoViewportTransform()
        view.configure(1280, 576, 1920, 1080, centerX = 604f, fitToHeight = true)
        fun shrink() {
            val anchor = requireNotNull(view.beginPinch(600f, 250f, 800f, 250f))
            view.updatePinch(anchor, 680f, 220f, 720f, 220f)
            assertTrue(view.zoom < 1f)
        }
        shrink()
        view.configure(1280, 576, 1920, 1080)
        assertEquals(view.base, view.displayRect())
        shrink()
        view.configure(576, 1280, 1920, 1080)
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
