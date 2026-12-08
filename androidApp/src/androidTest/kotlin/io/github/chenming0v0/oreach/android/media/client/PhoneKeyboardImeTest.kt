// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.graphics.Rect
import android.view.inputmethod.EditorInfo
import android.os.SystemClock
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import io.github.chenming0v0.oreach.android.MainActivity
import io.github.chenming0v0.oreach.media.client.KeyboardDesktopFixture
import io.github.chenming0v0.oreach.ui.keymap.KeymapState
import io.github.chenming0v0.oreach.ui.session.*
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** 用正式手机界面检查键盘浮层、视频边界和指针拖动。 */
class PhoneKeyboardImeTest {
    @Test fun nativeKeyboardStaysBelowTabsAndSwitchingPanelsClosesIt() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val state = RemoteSessionState(
            RemoteSessionInfo("输入法回归", path = RemotePath("本地验证", "直连", RemoteSource.SERVER)),
            RemoteSessionActions(stop = {}, input = {}, directImeAvailable = true, pinchZoomAvailable = true),
            RemoteRuntimeState(active = true, watchOnly = false),
        )
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var root: ViewGroup
            lateinit var media: AndroidMediaView
            lateinit var leave: () -> Unit
            var mouseMoves = 0
            var lastMouseX: Double? = null
            var keyboardBottomInsetPx = 0
            val desktop = KeyboardDesktopFixture()
            val evidence = org.json.JSONArray()
            scenario.onActivity { activity ->
                root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
                val compose = (root.getChildAt(0) as ViewGroup).getChildAt(0) as ComposeView
                val mapper = ClientInputMapper { batch ->
                    val events = JSONObject(batch).getJSONArray("events")
                    for (i in 0 until events.length()) {
                        val event = events.getJSONObject(i)
                        desktop.accept(event)
                        if (event.getString("kind") == "mouse_virtual") {
                            val x = event.getDouble("x")
                            if (lastMouseX != null && lastMouseX != x) mouseMoves++
                            lastMouseX = x
                        }
                    }
                }
                mapper.capabilities = ClientInputMapper.Capabilities(true, true, true, true, true, true, false)
                mapper.supportsLocalCursor = true
                mapper.session(11, 3, true)
                media = AndroidMediaView(activity, desktop::attach, desktop::detach, mapper)
                val keymap = KeymapState()
                compose.setContent {
                    OreachTheme(dark = true, popupHost = false) {
                        PhoneRemoteScreen(state, keymap, mediaContent = { modifier, options ->
                            AndroidView(factory = { media }, modifier = modifier, update = {
                                it.setDisplayOptions(options.displayMode, options.avoidDisplayCutout, options.fitCenterOffsetPx)
                                it.setTouchMode(ClientInputMapper.TouchMode.TRACKPAD, options.pinchZoom)
                                it.input.nativePointerEnabled = options.nativePointerEnabled
                                it.setDirectTextInput(options.textInput, options.imeShowRequest)
                                it.setPhysicalKeyboardActive(options.nativeKeyboardEnabled)
                                keyboardBottomInsetPx = options.keyboardBottomInsetPx
                                it.setKeyboardBottomInset(keyboardBottomInsetPx)
                            })
                        })
                    }
                }
                leave = activity.enterRemoteSession()
            }
            fun awaitState(message: String, check: () -> Boolean) {
                val deadline = SystemClock.uptimeMillis() + 8_000
                do {
                    var ready = false
                    instrumentation.waitForIdleSync()
                    scenario.onActivity { ready = check() }
                    if (ready) return
                    SystemClock.sleep(32)
                } while (SystemClock.uptimeMillis() < deadline)
                if (InstrumentationRegistry.getArguments().getString("captureIme") == "true") {
                    device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null), "ime-failure.png"))
                }
                var details = ""
                scenario.onActivity {
                    val insets = ViewCompat.getRootWindowInsets(root)
                    details = "tab=${state.keyboardTab}, editor=${media.onCheckIsTextEditor()}, focus=${media.hasFocus()}/${media.hasWindowFocus()}, " +
                        "ime=${insets?.isVisible(WindowInsetsCompat.Type.ime())}/${insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom}, padding=${root.paddingBottom}"
                }
                fail("$message；$details")
            }
            fun awaitIme(visible: Boolean) = awaitState("输入法未切换到预期状态：$visible") {
                val insets = ViewCompat.getRootWindowInsets(root)
                insets != null && insets.isVisible(WindowInsetsCompat.Type.ime()) == visible &&
                    root.paddingBottom == 0 && media.onCheckIsTextEditor() == visible
            }
            fun tap(text: String) {
                device.waitForIdle()
                requireNotNull(device.wait(Until.findObject(By.text(text)), 5_000)) { "缺少按钮：$text" }.click()
                device.waitForIdle()
            }
            fun videoBounds(): Rect {
                val video = media.surfaceView
                val location = IntArray(2).also(video::getLocationOnScreen)
                return Rect(location[0], location[1], location[0] + video.width, location[1] + video.height)
            }
            fun capture(name: String) {
                scenario.onActivity {
                    assertTrue("测试桌面必须进入实际视频 Surface", desktop.draw())
                    val frame = videoBounds()
                    evidence.put(JSONObject().put("stage", name).put("keyboardBottomInsetPx", keyboardBottomInsetPx)
                        .put("frame", frame.toShortString()).put("cursorVisible", media.input.cursor.visible)
                        .put("cursorX", media.input.cursor.x).put("cursorY", media.input.cursor.y)
                        .put("cursorScreenY", media.input.cursor.screenY(frame.top.toFloat(), frame.height().toFloat()))
                        .put("fieldFocused", desktop.focused).put("text", desktop.text))
                }
                instrumentation.waitForIdleSync()
                // 留出 Surface 合成帧，截图读取模拟器实际显示内容。
                SystemClock.sleep(120)
                if (InstrumentationRegistry.getArguments().getString("captureIme") == "true") {
                    val directory = instrumentation.targetContext.getExternalFilesDir(null)
                    assertTrue(device.takeScreenshot(File(directory, "keyboard-$name.png")))
                    File(directory, "keyboard-evidence.json").writeText(evidence.toString(2))
                }
            }
            fun swipeAboveTabs() {
                val tabs = requireNotNull(device.findObject(By.desc("收起键盘"))).visibleBounds
                val video = Rect()
                var previousMoves = 0
                scenario.onActivity { video.set(videoBounds()); previousMoves = mouseMoves }
                val visibleTop = IntArray(2).also(root::getLocationOnScreen)[1]
                val y = (maxOf(video.top, visibleTop) + tabs.top) / 2
                assertTrue(device.swipe(video.centerX() - 24, y, video.centerX() + 24, y, 8))
                awaitState("在键盘上方滑动应更新远端鼠标坐标") { mouseMoves > previousMoves }
            }
            fun checkKeyboardLayout() {
                awaitIme(true)
                val close = requireNotNull(device.wait(Until.findObject(By.desc("收起键盘")), 5_000))
                val bounds = close.visibleBounds
                scenario.onActivity {
                    val position = IntArray(2).also(root::getLocationOnScreen)
                    val ime = requireNotNull(ViewCompat.getRootWindowInsets(root)).getInsets(WindowInsetsCompat.Type.ime())
                    val keyboardTop = position[1] + root.height - ime.bottom
                    assertTrue("切换栏应贴住软键盘上沿：$bounds / $keyboardTop", abs(bounds.bottom - keyboardTop) <= 2)
                    assertEquals(root.height, media.height)
                    assertTrue("键盘遮挡高度必须包含切换栏", abs(keyboardBottomInsetPx - (position[1] + root.height - bounds.top)) <= 2)
                    val frame = videoBounds()
                    val cursorY = media.input.cursor.screenY(frame.top.toFloat(), frame.height().toFloat())
                    assertTrue("指针应留在键盘上方", cursorY < bounds.top - 24f * media.resources.displayMetrics.density)
                    assertTrue("切换输入法后应恢复原鼠标指针", media.input.cursor.visible)
                    val inputBottom = frame.top + desktop.field.bottom / 720f * frame.height()
                    assertTrue("刚点击的底部输入框应完整露在键盘上方", inputBottom < bounds.top)
                    assertTrue(media.onCheckIsTextEditor())
                }
                for (label in listOf("输入法", "快捷键", "电脑键盘")) assertNotNull(device.findObject(By.text(label)))
                assertFalse(device.hasObject(By.text("编辑后发送")))
            }
            val frames = mutableSetOf<Rect>()
            val observeFrame = ViewTreeObserver.OnPreDrawListener { frames.add(videoBounds()); true }
            try {
                awaitState("远控界面未准备好") {
                    media.width > media.height && media.surfaceView.height > 0 && media.hasWindowFocus()
                }
                lateinit var initialVideo: Rect
                scenario.onActivity {
                    initialVideo = videoBounds()
                    root.viewTreeObserver.addOnPreDrawListener(observeFrame)
                }
                awaitState("远端测试桌面尚未就绪") { desktop.draw() }
                // 通过触控板滑动移动真实指针，再点击输入框；不直接改写指针位置。
                val dy = ((640f / 719f - 0.5f) * (initialVideo.height() - 1)).toInt()
                val touchY = initialVideo.top + 60
                assertTrue(device.swipe(initialVideo.centerX(), touchY, initialVideo.centerX(), touchY + dy, 12))
                assertTrue(device.click(initialVideo.centerX(), touchY + dy))
                awaitState("底部输入框未收到真实鼠标点击") { desktop.focused && desktop.clicks > 0 }
                val clickedY = media.input.cursor.y
                capture("01-bottom-input-clicked")
                tap("键盘")
                checkKeyboardLayout()
                scenario.onActivity {
                    assertEquals("键盘避让不能改变远端输入目标", clickedY, media.input.cursor.y, 0.0001f)
                    assertTrue(requireNotNull(media.onCreateInputConnection(EditorInfo())).commitText("keyboard target visible", 1))
                    assertEquals("keyboard target visible", desktop.text)
                }
                capture("02-ime-target-visible")
                swipeAboveTabs()
                val tabs = requireNotNull(device.findObject(By.desc("收起键盘"))).visibleBounds
                var beforePan = 0f
                scenario.onActivity { beforePan = media.surfaceView.translationY }
                assertTrue(device.swipe(initialVideo.centerX(), tabs.top - 48, initialVideo.centerX(), tabs.top - 16, 10))
                awaitState("指针进入键盘上方触发区时应继续向下浏览桌面") { media.surfaceView.translationY < beforePan - 5f }
                capture("03-pointer-moved-with-ime")
                tap("快捷键")
                awaitIme(false)
                scenario.onActivity { assertEquals(RemoteKeyboardTab.SHORTCUTS, state.keyboardTab) }
                swipeAboveTabs()
                capture("04-shortcuts")
                tap("电脑键盘")
                awaitIme(false)
                scenario.onActivity { assertEquals(RemoteKeyboardTab.PC, state.keyboardTab) }
                swipeAboveTabs()
                capture("05-pc-keyboard")
                tap("输入法")
                checkKeyboardLayout()
                capture("06-ime-restored")
                requireNotNull(device.findObject(By.desc("收起键盘"))).click()
                awaitIme(false)
                assertNotNull(device.wait(Until.findObject(By.text("键盘")), 5_000))
                device.waitForIdle()
                awaitState("收起键盘后画面应完成回弹") { abs(media.surfaceView.translationY) < 0.1f }
                capture("07-keyboard-closed")
                scenario.onActivity {
                    assertNull(state.keyboardTab)
                    assertTrue("键盘只改变平移，每一帧都应保持原视频尺寸",
                        frames.all { it.width() == initialVideo.width() && it.height() == initialVideo.height() })
                }
            } finally {
                scenario.onActivity {
                    root.viewTreeObserver.removeOnPreDrawListener(observeFrame)
                    media.setDirectTextInput(false)
                    leave()
                }
            }
        }
    }
}
