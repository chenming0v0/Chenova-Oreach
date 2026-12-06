// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.graphics.RectF
import android.os.Build
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClientInputMapperTest {
    @Test fun capturedMouseUsesRelativeAxesAndCaptureLossReleasesHeldKeys() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        val batches = mutableListOf<JSONObject>()
        val mapper = ClientInputMapper { batches.add(JSONObject(it)) }
        mapper.capabilities = ClientInputMapper.Capabilities(true, true, true, true, true, true, false)
        mapper.geometry(RectF(0f, 0f, 1000f, 600f), 1920, 1080)
        mapper.session(21, 4, true); mapper.focus(true)
        mapper.nativePointerEnabled = false
        mapper.pointerCaptureChanged(true)
        val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
        val coordinates = MotionEvent.PointerCoords().apply {
            x = 13f; y = -8f
        }
        val captured = MotionEvent.obtain(0, 10, MotionEvent.ACTION_MOVE, 1, arrayOf(properties), arrayOf(coordinates),
            0, 0, 1f, 1f, 1, 0, InputDevice.SOURCE_MOUSE_RELATIVE, 0)
        try {
            assertTrue(mapper.capturedPointer(captured))
            val relative = batches.last().getJSONArray("events").getJSONObject(0)
            assertEquals("mouse_relative", relative.getString("kind"))
            assertEquals(13, relative.getInt("dx")); assertEquals(-8, relative.getInt("dy"))
        } finally { captured.recycle() }
        assertTrue(mapper.key(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)))
        mapper.pointerCaptureChanged(false)
        assertEquals("release_all", batches.last().getJSONArray("events").getJSONObject(0).getString("kind"))
        val afterLoss = MotionEvent.obtain(0, 20, MotionEvent.ACTION_MOVE, 1, arrayOf(properties), arrayOf(coordinates),
            0, 0, 1f, 1f, 1, 0, InputDevice.SOURCE_MOUSE_RELATIVE, 0)
        try { assertFalse(mapper.capturedPointer(afterLoss)) } finally { afterLoss.recycle() }
    }

    @Test fun capturedTouchpadUsesRelativeAxesAndPreservesBatchedMotion() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        val batches = mutableListOf<JSONObject>()
        val mapper = ClientInputMapper { batches.add(JSONObject(it)) }
        mapper.capabilities = ClientInputMapper.Capabilities(true, true, true, true, true, true, false)
        mapper.geometry(RectF(0f, 0f, 1000f, 600f), 1920, 1080)
        mapper.session(21, 4, true); mapper.focus(true); mapper.pointerCaptureChanged(true)
        val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        fun coordinates(dx: Float, dy: Float) = MotionEvent.PointerCoords().apply {
            x = 500f; y = 300f
            setAxisValue(MotionEvent.AXIS_RELATIVE_X, dx)
            setAxisValue(MotionEvent.AXIS_RELATIVE_Y, dy)
        }
        val event = MotionEvent.obtain(0, 10, MotionEvent.ACTION_MOVE, 1, arrayOf(properties), arrayOf(coordinates(2f, -3f)),
            0, 0, 1f, 1f, 1, 0, InputDevice.SOURCE_TOUCHPAD, 0)
        try {
            event.addBatch(20, arrayOf(coordinates(5f, 1f)), 0)
            assertEquals(1, event.historySize)
            assertTrue(mapper.capturedPointer(event))
            val relative = batches.single().getJSONArray("events").getJSONObject(0)
            assertEquals("mouse_relative", relative.getString("kind"))
            assertEquals(7, relative.getInt("dx")); assertEquals(-2, relative.getInt("dy"))
            event.source = InputDevice.SOURCE_MOUSE
            assertFalse(mapper.capturedPointer(event))
            assertEquals(1, batches.size)
        } finally { event.recycle() }
    }

    @Test fun unpluggingKeyboardWithCtrlHeldReleasesInput() {
        val batches = mutableListOf<JSONObject>()
        val mapper = ClientInputMapper { batches.add(JSONObject(it)) }
        mapper.capabilities = ClientInputMapper.Capabilities(false, false, false, false, true, false, false)
        mapper.session(7, 3, true); mapper.focus(true)
        val ctrl = KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, 0, KeyEvent.META_CTRL_ON, 17, 0)
        assertTrue(mapper.key(ctrl))
        mapper.deviceRemoved(23)
        assertEquals(1, batches.size)
        mapper.deviceRemoved(17)
        mapper.deviceRemoved(17)
        assertEquals(listOf("key", "release_all"), batches.map { it.getJSONArray("events").getJSONObject(0).getString("kind") })
    }

    @Test fun letterboxMouseFallbackFocusAndIme() {
        val batches = mutableListOf<JSONObject>()
        val mapper = ClientInputMapper { batches.add(JSONObject(it)) }
        mapper.capabilities = ClientInputMapper.Capabilities(true, true, true, true, true, true, false)
        mapper.geometry(RectF(100f, 50f, 900f, 500f), 1280, 720)
        mapper.session(7, 3, true); mapper.focus(true)
        val touch = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 500f, 275f, 0)
        try { assertTrue(mapper.motion(touch)) } finally { touch.recycle() }
        val events = batches.last().getJSONArray("events")
        assertEquals("mouse_absolute", events.getJSONObject(0).getString("kind"))
        assertEquals(0.5, events.getJSONObject(0).getDouble("x"), 0.0001)
        assertEquals(0.5, events.getJSONObject(0).getDouble("y"), 0.0001)
        assertEquals("mouse_button", events.getJSONObject(1).getString("kind"))
        mapper.focus(false)
        assertEquals("release_all", batches.last().getJSONArray("events").getJSONObject(0).getString("kind"))
        val count = batches.size; assertFalse(mapper.key(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)))
        assertEquals(count, batches.size)
        mapper.focus(true); mapper.textMode = true
        assertFalse(mapper.key(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)))
        assertTrue(mapper.text("云端输入🙂"))
        assertEquals("utf8_text", batches.last().getJSONArray("events").getJSONObject(0).getString("kind"))
    }

    private fun fingerEvent(downTime: Long, eventTime: Long, action: Int, actionIndex: Int,
                            points: List<Pair<Int, Pair<Float, Float>>>): MotionEvent {
        val encoded = if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP)
            action or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT) else action
        val properties = Array(points.size) { index ->
            MotionEvent.PointerProperties().apply { id = points[index].first; toolType = MotionEvent.TOOL_TYPE_FINGER }
        }
        val coordinates = Array(points.size) { index ->
            MotionEvent.PointerCoords().apply {
                x = points[index].second.first; y = points[index].second.second; pressure = 1f; size = 1f
            }
        }
        return MotionEvent.obtain(downTime, eventTime, encoded, points.size, properties, coordinates,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    }

    @Test fun twoFingerScrollOnDirectTouchUsesWheelAndSuppressesTap() {
        val batches = mutableListOf<JSONObject>()
        val mapper = ClientInputMapper { batches.add(JSONObject(it)) }
        // 旧主机只提供绝对鼠标时，双指移动仍可驱动滚轮。
        mapper.capabilities = ClientInputMapper.Capabilities(true, true, true, true, true, true, false)
        mapper.geometry(RectF(0f, 0f, 1000f, 600f), 1280, 720)
        mapper.session(9, 2, true); mapper.focus(true)
        fun send(action: Int, actionIndex: Int, time: Long, vararg points: Pair<Int, Pair<Float, Float>>) {
            val event = fingerEvent(0, time, action, actionIndex, points.toList())
            try { assertTrue(mapper.motion(event)) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, 0, 1, 0 to (500f to 300f))
        assertEquals("down", batches.last().getJSONArray("events").getJSONObject(1).getString("action"))
        send(MotionEvent.ACTION_POINTER_DOWN, 1, 2, 0 to (500f to 300f), 1 to (540f to 300f))
        assertEquals("第二指按下必须撤销单指左键", "up",
            batches.last().getJSONArray("events").getJSONObject(0).getString("action"))
        val afterScrollStart = batches.size
        send(MotionEvent.ACTION_MOVE, 0, 3, 0 to (500f to 340f), 1 to (540f to 340f))
        val wheel = batches.last().getJSONArray("events").getJSONObject(0)
        assertEquals("wheel", wheel.getString("kind"))
        assertEquals(0, wheel.getInt("horizontal"))
        assertEquals(200, wheel.getInt("vertical"))
        send(MotionEvent.ACTION_POINTER_UP, 1, 4, 0 to (500f to 340f), 1 to (540f to 340f))
        send(MotionEvent.ACTION_MOVE, 0, 5, 0 to (520f to 350f))
        send(MotionEvent.ACTION_UP, 0, 6, 0 to (520f to 350f))
        val tail = (afterScrollStart until batches.size).flatMap { index ->
            val array = batches[index].getJSONArray("events")
            (0 until array.length()).map { array.getJSONObject(it) }
        }
        assertTrue("滚动结束不得点击", tail.none { it.getString("kind") == "mouse_button" })
        assertTrue("剩余单指不得移动鼠标", tail.none { it.getString("kind") == "mouse_absolute" })
    }

    @Test fun localTrackpadSendsTheDisplayedHotspotBeforeTapAndDragRelease() {
        val batches = mutableListOf<JSONObject>()
        val mapper = ClientInputMapper { batches += JSONObject(it) }
        mapper.capabilities = ClientInputMapper.Capabilities(true, true, true, true, false, false, false)
        mapper.supportsLocalCursor = true
        mapper.touchMode = ClientInputMapper.TouchMode.TRACKPAD
        mapper.geometry(RectF(50f, 20f, 451f, 221f), 1280, 720)
        mapper.session(9, 2, true)
        mapper.focus(true)
        fun send(action: Int, time: Long, x: Float) {
            val e = fingerEvent(0, time, action, 0, listOf(0 to (x to 100f)))
            try { assertTrue(mapper.motion(e)) } finally { e.recycle() }
        }
        fun last() = batches.last().getJSONArray("events")
        send(MotionEvent.ACTION_DOWN, 1, 80f)
        send(MotionEvent.ACTION_UP, 10, 80f)
        assertEquals("mouse_virtual", last().getJSONObject(0).getString("kind"))
        assertEquals(0.5, last().getJSONObject(0).getDouble("x"), 0.0001)
        assertEquals("down", last().getJSONObject(1).getString("action"))
        assertEquals("up", last().getJSONObject(2).getString("action"))
        send(MotionEvent.ACTION_DOWN, 20, 80f)
        send(MotionEvent.ACTION_MOVE, 400, 100f)
        assertEquals("down", last().getJSONObject(1).getString("action"))
        send(MotionEvent.ACTION_UP, 410, 120f)
        assertEquals(0.6, last().getJSONObject(0).getDouble("x"), 0.0001)
        assertEquals(mapper.cursor.x.toDouble(), last().getJSONObject(0).getDouble("x"), 0.0001)
        assertEquals("up", last().getJSONObject(1).getString("action"))
        mapper.focus(false)
        assertFalse(mapper.cursor.visible)
        assertEquals("release_all", last().getJSONObject(0).getString("kind"))
    }

    @Test fun twoFingerScrollOnTrackpadUsesWheelWithoutClick() {
        val batches = mutableListOf<JSONObject>()
        val mapper = ClientInputMapper { batches.add(JSONObject(it)) }
        mapper.capabilities = ClientInputMapper.Capabilities(true, true, true, true, true, true, false)
        mapper.touchMode = ClientInputMapper.TouchMode.TRACKPAD
        mapper.geometry(RectF(0f, 0f, 1000f, 600f), 1280, 720)
        mapper.session(9, 2, true); mapper.focus(true)
        fun send(action: Int, actionIndex: Int, time: Long, vararg points: Pair<Int, Pair<Float, Float>>) {
            val event = fingerEvent(0, time, action, actionIndex, points.toList())
            try { assertTrue(mapper.motion(event)) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, 0, 1, 0 to (500f to 300f))
        send(MotionEvent.ACTION_POINTER_DOWN, 1, 2, 0 to (500f to 300f), 1 to (540f to 300f))
        send(MotionEvent.ACTION_MOVE, 0, 3, 0 to (500f to 325f), 1 to (540f to 325f))
        assertEquals("wheel", batches.last().getJSONArray("events").getJSONObject(0).getString("kind"))
        assertEquals(125, batches.last().getJSONArray("events").getJSONObject(0).getInt("vertical"))
        send(MotionEvent.ACTION_POINTER_UP, 1, 4, 0 to (500f to 325f), 1 to (540f to 325f))
        send(MotionEvent.ACTION_UP, 0, 5, 0 to (500f to 325f))
        val all = batches.flatMap { batch ->
            val array = batch.getJSONArray("events")
            (0 until array.length()).map { array.getJSONObject(it) }
        }
        assertTrue("触控板双指滚动不得产生鼠标按键", all.none { it.getString("kind") == "mouse_button" })
    }
}
