// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.graphics.RectF
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PointerInputGestureTest {
    private class Fixture(zoomed: Boolean = true) {
        val events = mutableListOf<JSONObject>()
        val mapper = ClientInputMapper { batch ->
            val array = JSONObject(batch).getJSONArray("events")
            repeat(array.length()) { events += array.getJSONObject(it) }
        }
        val viewport = VideoViewportTransform().apply {
            configure(1000, 600, 1280, 720)
            if (zoomed) updatePinch(requireNotNull(beginPinch(450f, 300f, 550f, 300f)), 400f, 300f, 600f, 300f)
        }
        var viewportChanges = 0
        var viewportFinishes = 0
        val gesture = PointerZoomGesture(viewport, 8, finishViewport = { viewportFinishes++ }) { viewportChanges++ }
        var time = 0L

        init {
            mapper.capabilities = ClientInputMapper.Capabilities(true, true, true, true, false, false, false)
            mapper.supportsLocalCursor = true
            mapper.touchMode = ClientInputMapper.TouchMode.TRACKPAD
            val frame = viewport.displayRect()
            mapper.geometry(RectF(frame.left, frame.top, frame.right, frame.bottom), 1280, 720)
            mapper.session(9, 2, true)
            mapper.focus(true)
            events.clear()
        }

        fun send(action: Int, index: Int = 0, vararg fingers: Pair<Int, Pair<Float, Float>>) {
            val properties = fingers.map { (id, _) ->
                MotionEvent.PointerProperties().apply { this.id = id; toolType = MotionEvent.TOOL_TYPE_FINGER }
            }.toTypedArray()
            val coordinates = fingers.map { (_, point) ->
                MotionEvent.PointerCoords().apply { x = point.first; y = point.second; pressure = 1f; size = 1f }
            }.toTypedArray()
            val event = MotionEvent.obtain(0, ++time, action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                fingers.size, properties, coordinates, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { if (!gesture.consumes(event, 0, 0)) mapper.motion(event) } finally { event.recycle() }
        }

        fun pairDown() {
            send(MotionEvent.ACTION_DOWN, 0, 7 to (400f to 200f))
            send(MotionEvent.ACTION_POINTER_DOWN, 1, 7 to (400f to 200f), 3 to (500f to 200f))
        }
    }

    @Test fun zoomedScrollSurvivesEitherFingerLiftingAndReturning() {
        val f = Fixture()
        f.pairDown()
        f.send(MotionEvent.ACTION_MOVE, 0, 3 to (500f to 240f), 7 to (400f to 240f))
        f.send(MotionEvent.ACTION_POINTER_UP, 0, 3 to (500f to 240f), 7 to (400f to 240f))
        f.send(MotionEvent.ACTION_MOVE, 0, 7 to (400f to 260f))
        f.send(MotionEvent.ACTION_POINTER_DOWN, 0, 9 to (700f to 40f), 7 to (400f to 260f))
        f.send(MotionEvent.ACTION_MOVE, 0, 7 to (400f to 260f), 9 to (700f to 40f))
        f.send(MotionEvent.ACTION_MOVE, 0, 7 to (400f to 260f), 9 to (700f to 80f))
        f.send(MotionEvent.ACTION_POINTER_UP, 0, 7 to (400f to 260f), 9 to (700f to 80f))
        f.send(MotionEvent.ACTION_MOVE, 0, 9 to (700f to 100f))
        f.send(MotionEvent.ACTION_UP, 0, 9 to (700f to 100f))
        assertEquals(listOf(200, 100, 100, 100), f.events.map { it.getInt("vertical") })
        assertTrue(f.events.all { it.getString("kind") == "wheel" })
        assertEquals(0, f.viewportChanges)
        assertEquals(0, f.viewportFinishes)
        assertEquals(2f, f.viewport.zoom, 0f)
        assertEquals(0.5f, f.mapper.cursor.x, 0f)
        assertEquals(0.5f, f.mapper.cursor.y, 0f)

        f.events.clear()
        f.send(MotionEvent.ACTION_DOWN, 0, 1 to (400f to 200f))
        f.send(MotionEvent.ACTION_UP, 0, 1 to (400f to 200f))
        assertEquals(listOf("mouse_virtual", "mouse_button", "mouse_button"), f.events.map { it.getString("kind") })
        assertEquals(listOf("down", "up"), f.events.drop(1).map { it.getString("action") })
    }

    @Test fun stationaryFingerAndRepeatedSecondFingerStrokesRemainScrolls() {
        val f = Fixture()
        f.pairDown()
        f.send(MotionEvent.ACTION_MOVE, 0, 7 to (400f to 240f), 3 to (500f to 240f))
        repeat(3) { id ->
            val moving = if (id == 0) 3 else id + 20
            f.send(MotionEvent.ACTION_POINTER_UP, 1, 7 to (400f to 240f), moving to (500f to 240f))
            f.send(MotionEvent.ACTION_POINTER_DOWN, 1, 7 to (400f to 240f), id + 21 to (500f to 160f))
            f.send(MotionEvent.ACTION_MOVE, 0, 7 to (400f to 240f), id + 21 to (500f to 240f))
        }
        assertEquals(listOf(200, 200, 200, 200), f.events.map { it.getInt("vertical") })
        assertEquals(0, f.viewportChanges)
    }

    @Test fun pinchAndItsRemainingFingerNeverScrollOrClick() {
        val f = Fixture(zoomed = false)
        f.pairDown()
        f.send(MotionEvent.ACTION_MOVE, 0, 7 to (350f to 200f), 3 to (550f to 200f))
        assertEquals(2f, f.viewport.zoom, 0f)
        f.send(MotionEvent.ACTION_POINTER_UP, 1, 7 to (350f to 200f), 3 to (550f to 200f))
        f.send(MotionEvent.ACTION_MOVE, 0, 7 to (350f to 300f))
        f.send(MotionEvent.ACTION_UP, 0, 7 to (350f to 300f))
        assertTrue(f.events.isEmpty())
        f.pairDown()
        f.send(MotionEvent.ACTION_MOVE, 0, 7 to (400f to 240f), 3 to (500f to 240f))
        assertEquals("wheel", f.events.single().getString("kind"))
    }

    @Test fun cancelClearsTheScrollAndNextGestureCanPinch() {
        val f = Fixture()
        f.pairDown()
        f.send(MotionEvent.ACTION_MOVE, 0, 7 to (400f to 240f), 3 to (500f to 240f))
        f.send(MotionEvent.ACTION_CANCEL, 0, 7 to (400f to 240f), 3 to (500f to 240f))
        f.events.clear()
        f.pairDown()
        f.events.clear()
        f.send(MotionEvent.ACTION_MOVE, 0, 7 to (350f to 200f), 3 to (550f to 200f))
        assertEquals(4f, f.viewport.zoom, 0f)
        assertEquals(1, f.viewportChanges)
        assertTrue(f.events.isEmpty())
    }

    @Test fun minimumPinchRequestsOneReboundOnReleaseOrCancelWithoutScrolling() {
        for (end in listOf(MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL)) {
            val f = Fixture(zoomed = false)
            f.pairDown()
            f.send(MotionEvent.ACTION_MOVE, 0, 7 to (430f to 200f), 3 to (470f to 200f))
            assertEquals(0.85f, f.viewport.zoom, 0f)
            assertEquals(0, f.viewportFinishes)
            assertNotNull(f.viewport.beginRebound())
            f.send(end, 1, 7 to (430f to 200f), 3 to (470f to 200f))
            assertEquals(1, f.viewportFinishes)
            if (end == MotionEvent.ACTION_POINTER_UP) {
                f.send(MotionEvent.ACTION_MOVE, 0, 7 to (430f to 300f))
                f.send(MotionEvent.ACTION_UP, 0, 7 to (430f to 300f))
                assertEquals(1, f.viewportFinishes)
                assertTrue(f.events.isEmpty())
            } else assertTrue(f.events.all { it.getString("kind") == "release_all" })
        }
    }

    @Test fun liftingAnExtraFingerDoesNotStartTheRebound() {
        val f = Fixture(zoomed = false)
        f.pairDown()
        f.send(MotionEvent.ACTION_MOVE, 0, 7 to (430f to 200f), 3 to (470f to 200f))
        f.send(MotionEvent.ACTION_POINTER_DOWN, 2, 7 to (430f to 200f), 3 to (470f to 200f), 9 to (500f to 300f))
        f.send(MotionEvent.ACTION_POINTER_UP, 2, 7 to (430f to 200f), 3 to (470f to 200f), 9 to (500f to 300f))
        assertEquals(0, f.viewportFinishes)
        f.send(MotionEvent.ACTION_POINTER_UP, 0, 7 to (430f to 200f), 3 to (470f to 200f))
        assertEquals(1, f.viewportFinishes)
    }

    @Test fun trackpadCanStartInBlackSpaceWithoutChangingDirectTouchHitTesting() {
        val f = Fixture(zoomed = false)
        f.mapper.transformedGeometry(RectF(200f, -300f, 800f, 100f))
        f.send(MotionEvent.ACTION_DOWN, 0, 1 to (500f to 160f))
        f.send(MotionEvent.ACTION_MOVE, 0, 1 to (520f to 180f))
        f.send(MotionEvent.ACTION_UP, 0, 1 to (520f to 180f))
        assertTrue(f.events.any { it.getString("kind") == "mouse_virtual" })
        assertTrue(f.mapper.cursor.x > 0.5f)
        assertTrue(f.mapper.cursor.y > 0.5f)
        assertFalse(f.events.any { it.getString("kind") == "mouse_button" })

        f.mapper.touchMode = ClientInputMapper.TouchMode.DIRECT
        f.events.clear()
        f.send(MotionEvent.ACTION_DOWN, 0, 1 to (500f to 160f))
        f.send(MotionEvent.ACTION_UP, 0, 1 to (500f to 160f))
        assertTrue(f.events.isEmpty())
    }

    @Test fun restoredScreenHotspotIsSentToTheHostBeforeTheNextClick() {
        val f = Fixture(zoomed = false)
        val before = f.viewport.displayRect()
        val x = f.mapper.cursor.screenX(before.left, before.width)
        val y = f.mapper.cursor.screenY(before.top, before.height)
        f.viewport.updatePinch(requireNotNull(f.viewport.beginPinch(100f, 100f, 200f, 100f)), 50f, 100f, 250f, 100f)
        f.viewport.containCursorAt(x, y, f.mapper.cursor.bounds)
        val frame = f.viewport.displayRect()
        f.mapper.transformedGeometry(RectF(frame.left, frame.top, frame.right, frame.bottom))
        f.mapper.restoreCursorPosition(x, y)
        val restored = f.events.single()
        assertEquals(x, f.mapper.cursor.screenX(frame.left, frame.width), 0.001f)
        assertEquals(y, f.mapper.cursor.screenY(frame.top, frame.height), 0.001f)
        assertEquals(f.mapper.cursor.x.toDouble(), restored.getDouble("x"), 0.000001)
        f.send(MotionEvent.ACTION_DOWN, 0, 1 to (400f to 200f))
        f.send(MotionEvent.ACTION_UP, 0, 1 to (400f to 200f))
        assertEquals(restored.getDouble("x"), f.events[1].getDouble("x"), 0.000001)
        assertEquals("mouse_button", f.events[2].getString("kind"))
        assertEquals("down", f.events[2].getString("action"))
    }
}
