// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.*
import org.junit.Test

class KeyboardViewportTest {
    private fun viewport() = VideoViewportTransform().apply { configure(1000, 600, 1280, 720) }
    private fun visible(view: VideoViewportTransform) = Rect(0f, 0f, 1000f, 600f - view.bottomInset)
    private fun zoomTwice(view: VideoViewportTransform) {
        val anchor = requireNotNull(view.beginPinch(450f, 300f, 550f, 300f))
        view.updatePinch(anchor, 400f, 300f, 600f, 300f)
    }

    @Test fun keyboardReservesSpaceWithoutResizingOrResettingTheVideo() {
        val view = viewport()
        zoomTwice(view)
        val frame = view.displayRect()
        val base = view.base
        assertTrue(view.setBottomInset(324f))
        assertFalse(view.setBottomInset(324f))
        assertEquals(base, view.base)
        assertEquals(frame, view.displayRect())
        assertEquals(2f, view.zoom, 0f)
    }

    @Test fun unzoomedPointerTriggersAboveTheKeyboardAndCanReachTheDesktopBottom() {
        val view = viewport()
        view.setBottomInset(324f)
        val cursor = VirtualCursor().apply { show(0.5f, 0.2f) }
        val opening = view.displayRect()
        assertFalse(view.followCursor(cursor.x, cursor.y, visible(view), 32f))
        val triggerY = 600f - 324f - 32f
        val belowTrigger = (triggerY + 1f - opening.top) / (opening.height - 1f)
        cursor.show(cursor.x, belowTrigger)
        assertTrue(view.followCursor(cursor.x, cursor.y, visible(view), 32f))
        assertEquals(-1f, view.panY, 0.001f)
        repeat(30) {
            var frame = view.displayRect()
            cursor.move(0f, 30f, frame.width, frame.height)
            val remoteY = cursor.y
            view.followCursor(cursor.x, cursor.y, visible(view), 32f)
            frame = view.displayRect()
            assertEquals(triggerY, cursor.screenY(frame.top, frame.height), 0.001f)
            assertEquals(remoteY, cursor.y, 0f)
            assertEquals(opening.width, frame.width, 0f)
            assertEquals(opening.height, frame.height, 0f)
        }
        assertEquals(1f, cursor.y, 0f)
        assertEquals(triggerY + 1f, view.displayRect().bottom, 0.001f)
    }

    @Test fun switchingKeyboardHeightsMovesTheTriggerAndUncoveringDoesNotDragTheVideoBack() {
        val view = viewport()
        val cursor = VirtualCursor().apply { show(0.5f, 0.9f) }
        view.setBottomInset(324f)
        view.followCursor(cursor.x, cursor.y, visible(view), 32f)
        view.setBottomInset(468f)
        assertTrue(view.followCursor(cursor.x, cursor.y, visible(view), 32f))
        val raised = view.displayRect()
        assertEquals(100f, cursor.screenY(raised.top, raised.height), 0.001f)
        view.setBottomInset(324f)
        assertFalse(view.followCursor(cursor.x, cursor.y, visible(view), 32f))
        assertNull(view.beginBoundsRebound())
        assertEquals(raised, view.displayRect())
        assertEquals(1f, view.zoom, 0f)
    }

    @Test fun keyboardAddsItsFullHeightToTheUpwardPanLimit() {
        val view = viewport()
        val anchor = requireNotNull(view.beginPinch(450f, 300f, 550f, 300f))
        view.updatePinch(anchor, 400f, -4000f, 600f, -4000f)
        val previousPan = view.panY
        view.setBottomInset(324f)
        view.updatePinch(anchor, 400f, -4000f, 600f, -4000f)
        assertEquals(previousPan - 324f, view.panY, 0f)
        assertEquals(2f, view.zoom, 0f)
    }

    @Test fun closingTheKeyboardAtOpeningScaleAnimatesBackToTheOriginalFrame() {
        val view = viewport()
        val opening = view.displayRect()
        view.setBottomInset(468f)
        view.followCursor(0.5f, 0.9f, visible(view), 32f)
        val raised = view.displayRect()
        view.setBottomInset(0f)
        assertEquals(raised, view.displayRect())
        val animation = requireNotNull(view.beginBoundsRebound())
        view.updateRebound(animation, 0.5f)
        assertTrue(view.displayRect().top > raised.top)
        assertTrue(view.displayRect().top < opening.top)
        view.updateRebound(animation, 1f)
        assertEquals(opening, view.displayRect())
        assertFalse(view.followCursor(0.5f, 1f, visible(view), 32f))
    }

    @Test fun closingTheKeyboardOnlyClampsExcessPanAndKeepsTheZoom() {
        val view = viewport()
        zoomTwice(view)
        view.setBottomInset(468f)
        view.followCursor(0.5f, 1f, visible(view), 32f)
        val raised = view.panY
        assertTrue(raised < -view.base.height)
        view.setBottomInset(0f)
        val animation = requireNotNull(view.beginBoundsRebound())
        assertEquals(raised, view.panY, 0f)
        view.updateRebound(animation, 1f)
        assertEquals(-view.base.height, view.panY, 0f)
        assertEquals(2f, view.zoom, 0f)
        assertNull(view.beginBoundsRebound())
    }

    @Test fun closingTheKeyboardKeepsAnExistingZoomAndPanInsideNormalBounds() {
        val view = viewport()
        zoomTwice(view)
        view.setBottomInset(324f)
        view.followCursor(0.5f, 0.5f, visible(view), 32f)
        val before = view.displayRect()
        view.setBottomInset(0f)
        assertNull(view.beginBoundsRebound())
        assertEquals(before, view.displayRect())
    }

    @Test fun minimumPinchReboundsWithThePointerStillAboveTheKeyboard() {
        val view = viewport()
        view.setBottomInset(468f)
        val cursor = VirtualCursor().apply { show(0.5f, 0.9f) }
        val anchor = requireNotNull(view.beginPinch(400f, 100f, 600f, 100f))
        view.updatePinch(anchor, 480f, 100f, 520f, 100f)
        val target = view.keyboardRestingPanY(cursor.y, 32f)
        val animation = requireNotNull(view.beginRebound(target))
        view.updateRebound(animation, 1f)
        val frame = view.displayRect()
        assertEquals(1f, view.zoom, 0f)
        assertEquals(100f, cursor.screenY(frame.top, frame.height), 0.001f)
        assertEquals(0.9f, cursor.y, 0f)
        assertNull(view.beginRebound(target))
    }
}
