// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import androidx.compose.ui.geometry.Rect
import io.github.chenming0v0.oreach.domain.StreamPointerBounds
import org.junit.Assert.*
import org.junit.Test

class PointerViewportTest {
    @Test fun zoomKeepsScreenHotspotEvenWhenFingersAreFarAwayAndVideoHasBlackBars() {
        val view = VideoViewportTransform()
        view.configure(1000, 600, 1280, 720)
        val cursor = VirtualCursor().apply {
            bounds = StreamPointerBounds(1600, 1200, 1280, 720)
            show(0.8f, 0.8f)
        }
        val initial = view.displayRect()
        val screenX = cursor.screenX(initial.left, initial.width)
        val screenY = cursor.screenY(initial.top, initial.height)
        val anchor = requireNotNull(view.beginPinch(150f, 150f, 250f, 150f))
        for (spread in listOf(100f, 150f, 200f, 100f, 50f)) {
            view.updatePinch(anchor, 200f - spread, 120f, 200f + spread, 120f)
            view.containCursorAt(screenX, screenY, cursor.bounds)
            val frame = view.displayRect()
            cursor.show((screenX - frame.left) / (frame.width - 1f), (screenY - frame.top) / (frame.height - 1f))
            assertEquals(screenX, cursor.screenX(frame.left, frame.width), 0.001f)
            assertEquals(screenY, cursor.screenY(frame.top, frame.height), 0.001f)
            assertTrue(cursor.bounds.contains(cursor.x, cursor.y))
        }
    }

    @Test fun allFourEdgesFollowContinuouslyWithinTheToolbarSafeArea() {
        val view = VideoViewportTransform()
        view.configure(1000, 600, 1280, 720)
        val anchor = requireNotNull(view.beginPinch(450f, 300f, 550f, 300f))
        view.updatePinch(anchor, 400f, 300f, 600f, 300f)
        val visible = Rect(30f, 10f, 900f, 580f)
        val cursor = VirtualCursor().apply { show() }
        for ((dx, dy) in listOf(70f to 0f, -70f to 0f, 0f to 70f, 0f to -70f)) {
            repeat(40) {
                var frame = view.displayRect()
                cursor.move(dx, dy, frame.width, frame.height)
                val targetX = cursor.x; val targetY = cursor.y
                view.followCursor(cursor.x, cursor.y, visible, 32f)
                frame = view.displayRect()
                assertTrue(cursor.screenX(frame.left, frame.width) in 61.99f..868.01f)
                assertTrue(cursor.screenY(frame.top, frame.height) in 41.99f..548.01f)
                assertEquals(targetX, cursor.x, 0f)
                assertEquals(targetY, cursor.y, 0f)
            }
        }
    }

    @Test fun cursorContainmentKeepsBlackSpaceAvailableOnEverySide() {
        val bounds = StreamPointerBounds(1280, 720, 1280, 720)
        for ((dx, dy) in listOf(4000f to 0f, -4000f to 0f, 0f to 4000f, 0f to -4000f)) {
            val view = VideoViewportTransform()
            view.configure(1000, 600, 1280, 720)
            val anchor = requireNotNull(view.beginPinch(450f, 300f, 550f, 300f))
            view.updatePinch(anchor, 400f + dx, 300f + dy, 600f + dx, 300f + dy)
            view.containCursorAt(500f, 300f, bounds)
            val frame = view.displayRect()
            if (dx > 0f) assertEquals(500f, frame.left, 0f)
            if (dx < 0f) assertEquals(501f, frame.right, 0f)
            if (dy > 0f) assertEquals(300f, frame.top, 0f)
            if (dy < 0f) assertEquals(301f, frame.bottom, 0f)
            assertTrue(bounds.contains((500f - frame.left) / (frame.width - 1f),
                (300f - frame.top) / (frame.height - 1f)))
        }
    }

    @Test fun aCursorOutsideTheOpeningFrameCannotPullTheReboundOffCenter() {
        val view = VideoViewportTransform()
        view.configure(1000, 600, 1280, 720)
        val anchor = requireNotNull(view.beginPinch(400f, 300f, 600f, 300f))
        view.updatePinch(anchor, 650f, 400f, 700f, 400f)
        val start = requireNotNull(view.beginRebound())
        val bounds = StreamPointerBounds(1600, 1200, 1280, 720)
        for (progress in listOf(0f, 0.25f, 0.5f, 1f)) {
            view.updateRebound(start, progress)
            val frame = view.displayRect()
            view.containCursorAt(-100f, 700f, bounds)
            assertEquals(frame, view.displayRect())
        }
        assertEquals(view.base, view.displayRect())
    }

    @Test fun movingWithinTheCenterDoesNotPanAndResetRestoresTheBaseFrame() {
        val view = VideoViewportTransform()
        view.configure(1000, 600, 1280, 720)
        assertFalse(view.followCursor(1f, 1f, Rect(0f, 0f, 1000f, 600f), 32f))
        val anchor = requireNotNull(view.beginPinch(450f, 300f, 550f, 300f))
        view.updatePinch(anchor, 400f, 300f, 600f, 300f)
        val before = view.displayRect()
        assertFalse(view.followCursor(0.5f, 0.5f, Rect(0f, 0f, 1000f, 600f), 32f))
        assertEquals(before, view.displayRect())
        view.followCursor(1f, 1f, Rect(0f, 0f, 1000f, 600f), 32f)
        view.reset()
        assertEquals(view.base, view.displayRect())
    }
}
