// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.graphics.RectF
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.ui.unit.IntOffset
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.chenming0v0.oreach.android.MainActivity
import io.github.chenming0v0.oreach.ui.session.PhoneOverlayInsets
import io.github.chenming0v0.oreach.ui.session.RemoteDisplayMode
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class AndroidMediaViewPointerCaptureTest {
    private class SurfaceLifecycle {
        val created = CountDownLatch(1)
        val destroyed = CountDownLatch(1)
        @Volatile var createCount = 0
        @Volatile var destroyCount = 0
        @Volatile var lastSurface: Surface? = null
        fun created(surface: Surface) { lastSurface = surface; createCount++; created.countDown() }
        fun destroyed() { destroyCount++; destroyed.countDown() }
    }

    private class CaptureDriver : AndroidPointerCaptureDriver {
        var apiSupported = true
        var accept = true
        var throwOnRequest = false
        var captured = false
        var requests = 0
        var releases = 0
        override fun supported() = apiSupported
        override fun request(view: android.view.View) {
            requests++
            if (throwOnRequest) throw IllegalStateException("capture request failed")
            captured = accept
        }
        override fun release(view: android.view.View) { releases++; captured = false }
        override fun hasCapture(view: android.view.View) = apiSupported && captured
    }

    private data class Fixture(
        val view: AndroidMediaView,
        val surface: SurfaceLifecycle,
        val driver: CaptureDriver,
        val batches: MutableList<JSONObject>,
        val states: MutableList<Boolean?>,
    )

    private data class TouchPointer(val id: Int, val x: Float, val y: Float)

    private fun attach(scenario: ActivityScenario<MainActivity>, driver: CaptureDriver = CaptureDriver()): Fixture {
        lateinit var fixture: Fixture
        scenario.onActivity { activity ->
            val surface = SurfaceLifecycle()
            val batches = mutableListOf<JSONObject>()
            val states = mutableListOf<Boolean?>()
            val mapper = ClientInputMapper { batches.add(JSONObject(it)) }
            val view = AndroidMediaView(activity, surface::created, surface::destroyed, mapper, driver) { _, state -> states.add(state) }
            fixture = Fixture(view, surface, driver, batches, states)
            activity.setContentView(FrameLayout(activity).apply {
                addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            })
        }
        assertTrue("Android Surface 未创建", fixture.surface.created.await(10, TimeUnit.SECONDS))
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var ready = false
        while (!ready && SystemClock.elapsedRealtime() < deadline) {
            scenario.onActivity { ready = fixture.view.isAttachedToWindow && fixture.view.width > 0 && fixture.view.height > 0 }
            if (!ready) SystemClock.sleep(10)
        }
        assertTrue("AndroidMediaView 未完成布局", ready)
        scenario.onActivity {
            fixture.view.requestFocus()
            fixture.view.input.capabilities = ClientInputMapper.Capabilities(true, true, true, true, true, true, false)
            fixture.view.input.session(11, 3, true)
            fixture.view.input.focus(true)
            val child = fixture.view.surfaceView
            fixture.view.input.geometry(RectF(child.left.toFloat(), child.top.toFloat(), child.right.toFloat(), child.bottom.toFloat()), 1280, 720)
        }
        awaitViewFocus(scenario, fixture)
        return fixture
    }

    private fun awaitViewFocus(scenario: ActivityScenario<MainActivity>, fixture: Fixture) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var focused = false
        while (!focused && SystemClock.elapsedRealtime() < deadline) {
            scenario.onActivity {
                focused = fixture.view.isAttachedToWindow && fixture.view.hasFocus() && fixture.view.hasWindowFocus()
            }
            if (!focused) SystemClock.sleep(10)
        }
        assertTrue("AndroidMediaView 未取得窗口焦点", focused)
    }

    private fun pointerEvent(
        downTime: Long,
        eventTime: Long,
        action: Int,
        actionIndex: Int = 0,
        pointers: List<TouchPointer>,
    ): MotionEvent {
        val encodedAction = if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP)
            action or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT) else action
        val properties = Array(pointers.size) { index ->
            MotionEvent.PointerProperties().apply { id = pointers[index].id; toolType = MotionEvent.TOOL_TYPE_FINGER }
        }
        val coordinates = Array(pointers.size) { index ->
            MotionEvent.PointerCoords().apply {
                x = pointers[index].x; y = pointers[index].y; pressure = 1f; size = 1f
            }
        }
        return MotionEvent.obtain(downTime, eventTime, encodedAction, pointers.size, properties, coordinates,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    }

    private fun send(view: AndroidMediaView, event: MotionEvent) {
        try { assertTrue(view.dispatchTouchEvent(event)) } finally { event.recycle() }
    }

    private fun lastEvent(fixture: Fixture): JSONObject {
        val events = fixture.batches.last().getJSONArray("events")
        return events.getJSONObject(0)
    }

    private fun requestCapture(scenario: ActivityScenario<MainActivity>, fixture: Fixture) {
        scenario.onActivity { fixture.view.requestFocus() }
        awaitViewFocus(scenario, fixture)
        scenario.onActivity { fixture.view.setPointerCaptureRequested(true) }
        assertTrue("捕获请求没有到达平台", fixture.driver.requests > 0)
    }

    @Test fun pointerPinchPansAndSwitchingToDirectTouchRestoresTheMediaSurface() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val fixture = attach(scenario, CaptureDriver().apply { apiSupported = false })
            val originalSurface = fixture.surface.lastSurface
            scenario.onActivity {
                val view = fixture.view
                view.setTouchMode(ClientInputMapper.TouchMode.TRACKPAD, pinchZoom = true)
                val cx = view.width / 2f; val cy = view.height / 2f
                send(view, pointerEvent(0, 1, MotionEvent.ACTION_DOWN, pointers = listOf(TouchPointer(0, cx - 80f, cy))))
                send(view, pointerEvent(0, 2, MotionEvent.ACTION_POINTER_DOWN, 1,
                    listOf(TouchPointer(0, cx - 80f, cy), TouchPointer(1, cx + 80f, cy))))
                val afterPairDown = fixture.batches.size
                send(view, pointerEvent(0, 3, MotionEvent.ACTION_POINTER_DOWN, 2,
                    listOf(TouchPointer(0, cx - 80f, cy), TouchPointer(1, cx + 80f, cy), TouchPointer(2, cx, cy + 100f))))
                send(view, pointerEvent(0, 4, MotionEvent.ACTION_MOVE, pointers =
                    listOf(TouchPointer(0, cx - 80f, cy), TouchPointer(1, cx + 80f, cy), TouchPointer(2, cx + 300f, cy + 300f))))
                assertEquals("第三指移动不得改变双指缩放或发送远端输入", afterPairDown, fixture.batches.size)
                send(view, pointerEvent(0, 5, MotionEvent.ACTION_MOVE, pointers =
                    listOf(TouchPointer(0, cx - 150f, cy + 20f), TouchPointer(1, cx + 250f, cy + 20f), TouchPointer(2, cx + 300f, cy + 300f))))
                assertEquals(2.5f, view.surfaceView.scaleX, 0.02f)
                assertTrue(view.surfaceView.translationX > 0f)
                send(view, pointerEvent(0, 6, MotionEvent.ACTION_POINTER_UP, 1,
                    listOf(TouchPointer(0, cx - 150f, cy + 20f), TouchPointer(1, cx + 250f, cy + 20f), TouchPointer(2, cx + 300f, cy + 300f))))
                send(view, pointerEvent(0, 7, MotionEvent.ACTION_POINTER_UP, 1,
                    listOf(TouchPointer(0, cx - 150f, cy + 20f), TouchPointer(2, cx + 300f, cy + 300f))))
                send(view, pointerEvent(0, 8, MotionEvent.ACTION_UP, pointers = listOf(TouchPointer(0, cx - 150f, cy + 20f))))
                assertTrue("捏合和剩余手指抬起都不能操作远端", fixture.batches.isEmpty())
                view.setTouchMode(ClientInputMapper.TouchMode.DIRECT, pinchZoom = true)
                assertEquals(1f, view.surfaceView.scaleX, 0f)
                assertEquals(0f, view.surfaceView.translationX, 0f)
                // 缩放复位后，点击实际画面中心应映射到远端中心。
                val videoCenterX = (view.surfaceView.left + view.surfaceView.right) / 2f
                send(view, pointerEvent(10, 11, MotionEvent.ACTION_DOWN, pointers = listOf(TouchPointer(0, videoCenterX, cy))))
                val click = fixture.batches.last().getJSONArray("events")
                assertEquals("mouse_absolute", click.getJSONObject(0).getString("kind"))
                assertEquals(0.5, click.getJSONObject(0).getDouble("x"), 0.005)
                assertEquals("down", click.getJSONObject(1).getString("action"))
                send(view, pointerEvent(10, 12, MotionEvent.ACTION_CANCEL, pointers = listOf(TouchPointer(0, cx, cy))))
                assertEquals("release_all", lastEvent(fixture).getString("kind"))
                assertEquals(1, fixture.surface.createCount)
                assertEquals(0, fixture.surface.destroyCount)
                assertSame(originalSurface, fixture.surface.lastSurface)
            }
            scenario.onActivity { it.setContentView(FrameLayout(it)) }
            assertTrue("View退出后 Surface 未清理", fixture.surface.destroyed.await(10, TimeUnit.SECONDS))
            assertEquals(1, fixture.surface.destroyCount)
        }
    }

    @Test fun pointerZoomPreservesScreenPositionAndMovingToTheEdgePansTheSurface() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val fixture = attach(scenario, CaptureDriver().apply { apiSupported = false })
            scenario.onActivity {
                val view = fixture.view
                view.input.supportsLocalCursor = true
                view.setTouchMode(ClientInputMapper.TouchMode.TRACKPAD, pinchZoom = true)
                val cursor = view.input.cursor
                cursor.show(0.7f, 0.6f)
                fun screenPosition(): Pair<Float, Float> {
                    val child = view.surfaceView
                    val left = child.left + child.translationX + child.pivotX * (1f - child.scaleX)
                    val top = child.top + child.translationY + child.pivotY * (1f - child.scaleY)
                    return cursor.screenX(left, child.width * child.scaleX) to
                        cursor.screenY(top, child.height * child.scaleY)
                }
                val original = screenPosition()
                val cx = view.width / 2f; val cy = view.height / 2f
                send(view, pointerEvent(0, 1, MotionEvent.ACTION_DOWN, pointers = listOf(TouchPointer(7, cx - 50f, cy))))
                send(view, pointerEvent(0, 2, MotionEvent.ACTION_POINTER_DOWN, 1,
                    listOf(TouchPointer(7, cx - 50f, cy), TouchPointer(3, cx + 50f, cy))))
                for (spread in listOf(100f, 150f, 100f)) {
                    send(view, pointerEvent(0, 3, MotionEvent.ACTION_MOVE, pointers =
                        listOf(TouchPointer(7, cx - spread, cy), TouchPointer(3, cx + spread, cy))))
                    val position = screenPosition()
                    assertEquals(original.first, position.first, 0.01f)
                    assertEquals(original.second, position.second, 0.01f)
                }
                send(view, pointerEvent(0, 4, MotionEvent.ACTION_POINTER_UP, 1,
                    listOf(TouchPointer(7, cx - 100f, cy), TouchPointer(3, cx + 100f, cy))))
                send(view, pointerEvent(0, 5, MotionEvent.ACTION_UP, pointers = listOf(TouchPointer(7, cx - 100f, cy))))
                val panBefore = view.surfaceView.translationX
                send(view, pointerEvent(10, 11, MotionEvent.ACTION_DOWN, pointers = listOf(TouchPointer(7, cx, cy))))
                send(view, pointerEvent(10, 12, MotionEvent.ACTION_MOVE, pointers = listOf(TouchPointer(7, view.width - 1f, cy))))
                assertTrue(view.surfaceView.translationX < panBefore)
                val position = screenPosition()
                assertTrue(position.first >= view.paddingLeft)
                assertTrue(position.first < view.width - view.paddingRight)
                send(view, pointerEvent(10, 13, MotionEvent.ACTION_UP, pointers = listOf(TouchPointer(7, view.width - 1f, cy))))
                assertEquals(1, fixture.surface.createCount)
            }
        }
    }

    @Test fun railAndDisplayModeChangesMapTapsToTheSameSurface() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val fixture = attach(scenario, CaptureDriver().apply { apiSupported = false })
            val surface = fixture.surface.lastSurface
            scenario.onActivity {
                val view = fixture.view
                var overlay: PhoneOverlayInsets? = null
                view.onOverlayInsetsChanged = { overlay = it }
                for (mode in RemoteDisplayMode.entries) {
                    for (offset in listOf(-36f, 0f, -36f)) {
                        view.setDisplayOptions(mode, avoidCutout = false, fitCenterOffsetPx = offset)
                        view.forceLayout()
                        view.measure(
                            android.view.View.MeasureSpec.makeMeasureSpec(view.width, android.view.View.MeasureSpec.EXACTLY),
                            android.view.View.MeasureSpec.makeMeasureSpec(view.height, android.view.View.MeasureSpec.EXACTLY),
                        )
                        view.layout(view.left, view.top, view.right, view.bottom)
                        val child = view.surfaceView
                        val cx = (child.left + child.right) / 2f
                        val cy = (child.top + child.bottom) / 2f
                        val expectedOffset = if (mode == RemoteDisplayMode.FIT) offset else 0f
                        assertEquals(view.width / 2f + expectedOffset, cx, 0.51f)
                        assertEquals(0, view.paddingLeft)
                        assertEquals(0, view.paddingTop)
                        assertEquals(0, view.paddingRight)
                        assertEquals(0, view.paddingBottom)
                        assertEquals(1f, child.scaleX, 0f)
                        assertEquals(0f, child.translationX, 0f)
                        val gutter = child.left.coerceIn(view.paddingLeft, view.width - view.paddingRight)
                        assertEquals(PhoneOverlayInsets(IntOffset.Zero, gutter), overlay)
                        fixture.batches.clear()
                        send(view, pointerEvent(100, 101, MotionEvent.ACTION_DOWN,
                            pointers = listOf(TouchPointer(0, cx, cy))))
                        val mapped = fixture.batches.last().getJSONArray("events").getJSONObject(0)
                        assertEquals("mouse_absolute", mapped.getString("kind"))
                        assertEquals(0.5, mapped.getDouble("x"), 0.001)
                        assertEquals(0.5, mapped.getDouble("y"), 0.001)
                        send(view, pointerEvent(100, 102, MotionEvent.ACTION_UP,
                            pointers = listOf(TouchPointer(0, cx, cy))))
                    }
                }
                assertSame(surface, fixture.surface.lastSurface)
                assertEquals(1, fixture.surface.createCount)
                assertEquals(0, fixture.surface.destroyCount)
            }
        }
    }

    @Test fun screenTouchForwardsEachContactAndPointerModeScrollsWithoutZoom() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val fixture = attach(scenario, CaptureDriver().apply { apiSupported = false })
            scenario.onActivity {
                val view = fixture.view
                view.input.capabilities = view.input.capabilities.copy(touch = true)
                view.setTouchMode(ClientInputMapper.TouchMode.DIRECT, pinchZoom = true)
                val cx = view.width / 2f
                val cy = view.height / 2f
                val a = TouchPointer(7, cx - 40f, cy)
                val b = TouchPointer(3, cx + 40f, cy)
                val spread = listOf(b.copy(x = cx + 80f), a.copy(x = cx - 80f))
                send(view, pointerEvent(0, 1, MotionEvent.ACTION_DOWN, pointers = listOf(a)))
                send(view, pointerEvent(0, 2, MotionEvent.ACTION_POINTER_DOWN, 1, listOf(a, b)))
                send(view, pointerEvent(0, 3, MotionEvent.ACTION_MOVE, pointers = spread))
                send(view, pointerEvent(0, 4, MotionEvent.ACTION_POINTER_UP, 0, spread))
                send(view, pointerEvent(0, 5, MotionEvent.ACTION_UP, pointers = listOf(spread[1])))
                val touches = fixture.batches.flatMap { batch ->
                    val events = batch.getJSONArray("events")
                    (0 until events.length()).map(events::getJSONObject)
                }
                assertTrue(touches.all { it.getString("kind") == "touch" })
                assertEquals(listOf("down", "down", "move", "move", "up", "up"), touches.map { it.getString("action") })
                assertEquals(listOf(7, 3, 3, 7, 3, 7), touches.map { it.getInt("pointer_id") })
                assertTrue(touches[2].getDouble("x") > touches[1].getDouble("x"))
                assertTrue(touches[3].getDouble("x") < touches[0].getDouble("x"))
                assertEquals(1f, view.surfaceView.scaleX, 0f)

                view.setTouchMode(ClientInputMapper.TouchMode.TRACKPAD, pinchZoom = true)
                fixture.batches.clear()
                val moved = listOf(a.copy(y = cy + 60f), b.copy(y = cy + 60f))
                send(view, pointerEvent(10, 11, MotionEvent.ACTION_DOWN, pointers = listOf(a)))
                send(view, pointerEvent(10, 12, MotionEvent.ACTION_POINTER_DOWN, 1, listOf(a, b)))
                send(view, pointerEvent(10, 13, MotionEvent.ACTION_MOVE, pointers = moved))
                send(view, pointerEvent(10, 14, MotionEvent.ACTION_POINTER_UP, 1, moved))
                send(view, pointerEvent(10, 15, MotionEvent.ACTION_UP, pointers = listOf(moved[0])))
                val wheel = fixture.batches.single().getJSONArray("events").getJSONObject(0)
                assertEquals("wheel", wheel.getString("kind"))
                assertTrue(wheel.getInt("vertical") > 0)
                assertEquals(1f, view.surfaceView.scaleX, 0f)
            }
        }
    }

    @Test fun captureCallbackFocusLossAndSystemCancelReleasePressedInput() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val fixture = attach(scenario)
            requestCapture(scenario, fixture)
            assertTrue("只在平台确认后报告捕获", fixture.states.last() == true)
            scenario.onActivity {
                fixture.view.input.key(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A))
                fixture.driver.captured = false
                fixture.view.onPointerCaptureChange(false)
                assertFalse(fixture.states.last() == true)
                assertEquals("release_all", lastEvent(fixture).getString("kind"))
            }
            scenario.onActivity {
                fixture.driver.accept = true
                fixture.view.setPointerCaptureRequested(false)
                fixture.view.setPointerCaptureRequested(true)
                fixture.view.input.key(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_B))
                fixture.view.onWindowFocusChanged(false)
                assertEquals("release_all", lastEvent(fixture).getString("kind"))
            }
        }
    }

    @Test fun deniedAndThrowingCaptureRequestsStayClosedAndReleaseInput() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val denied = attach(scenario, CaptureDriver().apply { accept = false })
            requestCapture(scenario, denied)
            assertEquals(false, denied.states.last())
            scenario.onActivity { denied.view.setPointerCaptureRequested(false) }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val failed = attach(scenario, CaptureDriver().apply { throwOnRequest = true })
            scenario.onActivity { failed.view.input.key(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)) }
            requestCapture(scenario, failed)
            assertEquals(false, failed.states.last())
            assertEquals("release_all", lastEvent(failed).getString("kind"))
        }
    }

    @Test fun physicalKeyEventsReachProductionInputChannel() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val fixture = attach(scenario)
            scenario.onActivity {
                fixture.view.setPhysicalKeyboardActive(true)
                assertTrue("画面必须接收实体按键", fixture.view.dispatchKeyEvent(
                    KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)))
                assertTrue("实体按键抬起同样必须转发", fixture.view.dispatchKeyEvent(
                    KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A)))
            }
            val events = fixture.batches.flatMap { batch ->
                val array = batch.getJSONArray("events")
                (0 until array.length()).map { array.getJSONObject(it) }
            }
            assertEquals(2, events.size)
            assertEquals("key", events[0].getString("kind"))
            assertEquals(0x41, events[0].getInt("virtual_key"))
            assertEquals("down", events[0].getString("action"))
            assertEquals("key", events[1].getString("kind"))
            assertEquals("up", events[1].getString("action"))
            scenario.onActivity {
                fixture.view.setPhysicalKeyboardActive(false)
                fixture.batches.clear()
                fixture.view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_B))
                fixture.view.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_B))
                assertTrue("单独启用指针时不能转发实体按键", fixture.batches.isEmpty())
            }
        }
    }

    @Test fun directTextInputConnectsImeAndSendsCommittedText() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val fixture = attach(scenario)
            scenario.onActivity {
                fixture.view.setDirectTextInput(true)
                assertTrue("输入法直连必须成为可编辑视图", fixture.view.onCheckIsTextEditor())
                val connection = requireNotNull(fixture.view.onCreateInputConnection(android.view.inputmethod.EditorInfo()))
                assertTrue(connection.setComposingText("ni", 1))
                assertTrue(connection.setComposingText("nihao", 1))
                assertTrue("选词前拼音应留在手机", fixture.batches.isEmpty())
                assertTrue(connection.commitText("你好", 1))
                assertTrue(connection.finishComposingText())
                assertTrue(connection.setComposingText("shouji", 1))
                fixture.view.setDirectTextInput(false)
                fixture.view.setDirectTextInput(true)
                assertFalse("重开输入法后旧候选词不能发到远端", connection.commitText("手机", 1))
                assertFalse(connection.finishComposingText())
            }
            val event = fixture.batches.single().getJSONArray("events").getJSONObject(0)
            assertEquals("utf8_text", event.getString("kind"))
            assertEquals("你好", event.getString("text"))
            scenario.onActivity {
                fixture.view.setDirectTextInput(false)
                assertFalse("关闭直连后必须退出编辑态", fixture.view.onCheckIsTextEditor())
            }
        }
    }

    @Test fun pointerCaptureHidesLocalCursor() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val fixture = attach(scenario)
            requestCapture(scenario, fixture)
            scenario.onActivity {
                assertSame("捕获时必须隐藏本机指针", fixture.view.nullPointerIcon, fixture.view.pointerIcon)
                fixture.view.setPointerCaptureRequested(false)
                assertSame("退出捕获必须恢复本机指针", fixture.view.defaultPointerIcon, fixture.view.pointerIcon)
            }
        }
    }

    @Test fun capturedPointerCancelExitsCaptureAndReleasesAll() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val fixture = attach(scenario)
            requestCapture(scenario, fixture)
            scenario.onActivity {
                fixture.view.input.key(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A))
                val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
                val coordinates = MotionEvent.PointerCoords().apply { x = 20f; y = 20f }
                val cancel = MotionEvent.obtain(0, 15, MotionEvent.ACTION_CANCEL, 1, arrayOf(properties), arrayOf(coordinates),
                    0, 0, 1f, 1f, 1, 0, InputDevice.SOURCE_MOUSE_RELATIVE, 0)
                try { assertTrue(fixture.view.onCapturedPointerEvent(cancel)) } finally { cancel.recycle() }
                assertFalse(fixture.driver.captured)
                assertEquals(false, fixture.states.last())
                assertEquals("release_all", lastEvent(fixture).getString("kind"))
            }
        }
    }
}
