// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.input

import android.view.MotionEvent as M
import org.junit.Assert.*
import org.junit.Test

class AndroidTouchStateTest {
    @Test fun unsignedRemoteIdsAndMouseHaveDistinctLocalIds() {
        val state = AndroidTouchState()
        val first = state.down(0xffff_ffffL, 10f, 20f, 1f, 100L)
        state.accepted(first)
        val second = state.down(0L, 30f, 40f, 0.5f, 110L)
        state.accepted(second)
        val mouse = state.down(AndroidTouchState.MOUSE_POINTER, 50f, 60f, 1f, 120L)
        assertEquals(M.ACTION_DOWN, first.action)
        assertEquals(M.ACTION_POINTER_DOWN or (1 shl 8), second.action)
        assertEquals(M.ACTION_POINTER_DOWN or (2 shl 8), mouse.action)
        assertEquals(listOf(0, 1, 2), mouse.contacts.map { it.id })
        assertEquals(100L, mouse.downTime)
        assertEquals(listOf(10f, 30f, 50f), mouse.contacts.map { it.x })
    }

    @Test fun liftingFirstFingerKeepsGestureTimeAndReusedIdUsesArrayIndex() {
        val state = AndroidTouchState()
        state.down(10L, 10f, 20f, 1f, 100L).also(state::accepted)
        state.down(20L, 30f, 40f, 1f, 110L).also(state::accepted)
        val lifted = state.up(10L, 120L)!!
        assertEquals(M.ACTION_POINTER_UP, lifted.action)
        assertEquals(listOf(0, 1), lifted.contacts.map { it.id })
        state.accepted(lifted)
        val next = state.down(30L, 50f, 60f, 1f, 130L)
        assertEquals(listOf(1, 0), next.contacts.map { it.id })
        assertEquals(M.ACTION_POINTER_DOWN or (1 shl 8), next.action)
        assertEquals(100L, next.downTime)
        state.accepted(next)
        val nextUp = state.up(30L, 140L)!!
        assertEquals(M.ACTION_POINTER_UP or (1 shl 8), nextUp.action)
        state.accepted(nextUp)
        val lastUp = state.up(20L, 150L)!!
        assertEquals(M.ACTION_UP, lastUp.action)
        assertEquals(100L, lastUp.downTime)
        state.accepted(lastUp)
        assertEquals(200L, state.down(40L, 1f, 2f, 1f, 200L).downTime)
    }

    @Test fun releaseWithoutMappedPositionKeepsLastValidCoordinates() {
        val state = AndroidTouchState()
        state.down(1L, 10f, 20f, 0.3f, 100L).also(state::accepted)
        state.move(1L, 80f, 90f, 0.8f, 110L)!!.also(state::accepted)
        val released = state.up(1L, 120L)!!
        assertEquals(80f, released.contacts.single().x, 0f)
        assertEquals(90f, released.contacts.single().y, 0f)
        assertEquals(0f, released.contacts.single().pressure, 0f)
        assertEquals(100L, released.downTime)
    }

    @Test fun rejectedUpAndCancelRemainAvailableForCleanupRetry() {
        val state = AndroidTouchState()
        state.down(1L, 10f, 20f, 1f, 100L).also(state::accepted)
        state.up(1L, 120L)!!
        assertTrue(state.contains(1L))
        val cancel = state.cancel(130L)!!
        assertEquals(M.ACTION_CANCEL, cancel.action)
        assertTrue(state.contains(1L))
        val retry = state.cancel(140L)!!
        assertEquals(cancel.contacts, retry.contacts)
        state.accepted(retry)
        assertFalse(state.contains(1L))
        assertNull(state.cancel(150L))
    }

    @Test fun cancellingMixedTouchAndMouseReleasesWholeGesture() {
        val state = AndroidTouchState()
        state.down(123L, 10f, 20f, 1f, 100L).also(state::accepted)
        state.down(AndroidTouchState.MOUSE_POINTER, 30f, 40f, 1f, 110L).also(state::accepted)
        val cancelled = state.cancel(120L)!!
        assertEquals(2, cancelled.contacts.size)
        state.accepted(cancelled)
        assertNull(state.move(123L, 1f, 2f, 1f, 130L))
        assertNull(state.up(AndroidTouchState.MOUSE_POINTER, 140L))
        val fresh = state.down(9L, 1f, 2f, 1f, 150L)
        assertEquals(M.ACTION_DOWN, fresh.action)
        assertEquals(150L, fresh.downTime)
    }

    @Test fun thirtyTwoPointersAreStableAndOverflowDoesNotCorruptState() {
        val state = AndroidTouchState()
        repeat(32) { index -> state.down(index.toLong() * 1000L, 1f, 2f, 1f, 100L + index).also(state::accepted) }
        assertThrows(IllegalStateException::class.java) { state.down(999L, 1f, 2f, 1f, 200L) }
        val moved = state.move(0L, 5f, 6f, 1f, 210L)!!
        assertEquals((0..31).toList(), moved.contacts.map { it.id })
        assertEquals(100L, moved.downTime)
        state.up(15000L, 220L)!!.also(state::accepted)
        val inserted = state.down(999L, 1f, 2f, 1f, 230L)
        assertEquals(15, inserted.contacts.last().id)
        assertEquals(M.ACTION_POINTER_DOWN or (31 shl 8), inserted.action)
    }

    @Test fun duplicateDownMovesExistingFingerAndUnknownUpDoesNothing() {
        val state = AndroidTouchState()
        state.down(42L, 10f, 20f, 1f, 100L).also(state::accepted)
        val duplicate = state.down(42L, 30f, 40f, 1f, 110L)
        assertEquals(M.ACTION_MOVE, duplicate.action)
        assertEquals(1, duplicate.contacts.size)
        assertEquals(100L, duplicate.downTime)
        assertNull(state.up(88L, 120L))
        assertTrue(state.contains(42L))
    }
}
