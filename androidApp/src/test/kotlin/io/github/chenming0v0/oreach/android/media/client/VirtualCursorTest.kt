// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import io.github.chenming0v0.oreach.domain.StreamPointerBounds
import org.junit.Assert.*
import org.junit.Test

class VirtualCursorTest {
    @Test fun stalledVideoAndZoomUseTheSameHotspot() {
        val cursor = VirtualCursor()
        val updates = mutableListOf<Pair<Float, Float>>()
        cursor.onChange = { updates += cursor.x to cursor.y }
        cursor.show()
        repeat(10) { cursor.move(2f, -1f, 401f, 201f) }
        assertEquals(11, updates.size)
        assertEquals(0.55f, cursor.x, 0.0001f)
        assertEquals(0.45f, cursor.y, 0.0001f)
        assertEquals(320f, cursor.screenX(100f, 401f), 0.001f)
        assertEquals(140f, cursor.screenY(50f, 201f), 0.001f)
        assertEquals(400f, cursor.screenX(-40f, 801f), 0.001f)
        assertEquals(11, updates.size)
    }

    @Test fun clampsToDesktopInsideEncodedBlackBarsAndResetsBetweenSessions() {
        val cursor = VirtualCursor().apply { bounds = StreamPointerBounds(1600, 1200, 1280, 720) }
        cursor.move(-2000f, -2000f, 1280f, 720f)
        assertEquals(160f, cursor.screenX(0f, 1280f), 0.001f)
        cursor.move(3000f, 3000f, 1280f, 720f)
        assertEquals(1119f, cursor.screenX(0f, 1280f), 0.001f)
        assertEquals(719f, cursor.screenY(0f, 720f), 0.001f)
        cursor.hide()
        assertFalse(cursor.visible)
        cursor.show()
        assertEquals(1119f, cursor.screenX(0f, 1280f), 0.001f)
        cursor.reset()
        assertFalse(cursor.visible)
        assertEquals(0.5f, cursor.x, 0f)
        assertEquals(0.5f, cursor.y, 0f)
    }
}
