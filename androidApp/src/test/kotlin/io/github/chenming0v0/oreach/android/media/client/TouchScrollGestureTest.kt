// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import org.junit.Assert.*
import org.junit.Test

class TouchScrollGestureTest {
    private fun finger(id: Int, y: Float) = TouchScrollGesture.Contact(id, 100f + id * 20f, y)

    @Test fun remainingFingerScrollsAndReplacingEitherFingerDoesNotJump() {
        val scroll = TouchScrollGesture()
        scroll.begin(listOf(finger(7, 100f), finger(3, 100f)))
        assertEquals(200, scroll.move(listOf(finger(3, 140f), finger(7, 140f))))
        assertTrue(scroll.scrolling)
        scroll.rebase(listOf(finger(7, 140f)))
        assertEquals(100, scroll.move(listOf(finger(7, 160f))))
        scroll.rebase(listOf(finger(7, 160f), finger(9, 20f)))
        assertEquals(0, scroll.move(listOf(finger(9, 20f), finger(7, 160f))))
        assertEquals(50, scroll.move(listOf(finger(9, 40f), finger(7, 160f))))
        scroll.rebase(listOf(finger(9, 40f)))
        assertEquals(100, scroll.move(listOf(finger(9, 60f))))
        scroll.rebase(listOf(finger(2, 300f), finger(9, 60f)))
        assertEquals(-100, scroll.move(listOf(finger(9, 40f), finger(2, 280f))))
    }

    @Test fun thresholdIsOnlyRequiredOnceAndAllFingersUpResetIt() {
        val scroll = TouchScrollGesture()
        scroll.begin(listOf(finger(0, 100f), finger(1, 100f)))
        assertEquals(0, scroll.move(listOf(finger(0, 110f), finger(1, 110f))))
        assertFalse(scroll.scrolling)
        assertEquals(75, scroll.move(listOf(finger(0, 125f), finger(1, 125f))))
        scroll.rebase(listOf(finger(1, 125f)))
        assertEquals(5, scroll.move(listOf(finger(1, 126f))))
        scroll.rebase(emptyList())
        assertFalse(scroll.active)
        assertFalse(scroll.scrolling)
        scroll.begin(listOf(finger(0, 100f), finger(1, 100f)))
        assertEquals(0, scroll.move(listOf(finger(0, 101f), finger(1, 101f))))
    }

    @Test fun thirdFingerDoesNotMoveTheSelectedPair() {
        val scroll = TouchScrollGesture()
        scroll.begin(listOf(finger(0, 100f), finger(1, 100f)))
        assertEquals(150, scroll.move(listOf(finger(0, 130f), finger(1, 130f))))
        scroll.rebase(listOf(finger(2, 500f), finger(1, 130f), finger(0, 130f)))
        assertEquals(0, scroll.move(listOf(finger(2, 600f), finger(0, 130f), finger(1, 130f))))
        scroll.rebase(listOf(finger(0, 130f), finger(2, 600f)))
        assertEquals(50, scroll.move(listOf(finger(0, 140f), finger(2, 610f))))
    }
}
