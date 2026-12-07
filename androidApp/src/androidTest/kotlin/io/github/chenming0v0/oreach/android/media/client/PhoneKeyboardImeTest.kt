// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.graphics.Rect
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
            RemoteSessionActions(stop = {}, input = {}, directImeAvailable = true),
            RemoteRuntimeState(active = true, watchOnly = false),
        )
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var root: ViewGroup
            lateinit var media: AndroidMediaView
            lateinit var leave: () -> Unit
            var mouseMoves = 0
            scenario.onActivity { activity ->
                root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
                val compose = (root.getChildAt(0) as ViewGroup).getChildAt(0) as ComposeView
                val mapper = ClientInputMapper { batch ->
                    val events = JSONObject(batch).getJSONArray("events")
                    for (i in 0 until events.length()) {
                        val event = events.getJSONObject(i)
                        if (event.getString("kind") == "mouse_relative" && event.getInt("dx") != 0) mouseMoves++
                    }
                }
                mapper.capabilities = ClientInputMapper.Capabilities(true, true, true, true, true, true, false)
                mapper.session(11, 3, true)
                media = AndroidMediaView(activity, {}, {}, mapper)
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
            fun swipeAboveTabs() {
                val tabs = requireNotNull(device.findObject(By.desc("收起键盘"))).visibleBounds
                val video = Rect()
                var previousMoves = 0
                scenario.onActivity { video.set(videoBounds()); previousMoves = mouseMoves }
                val y = (video.top + tabs.top) / 2
                assertTrue(device.swipe(video.centerX() - 24, y, video.centerX() + 24, y, 8))
                awaitState("在键盘上方滑动应发出相对鼠标位移") { mouseMoves > previousMoves }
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
                tap("键盘")
                checkKeyboardLayout()
                swipeAboveTabs()
                // 仅在人工回归请求时保存截图，不改变正式界面的行为。
                if (InstrumentationRegistry.getArguments().getString("captureIme") == "true") {
                    assertTrue(device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null), "ime-layout.png")))
                }
                tap("快捷键")
                awaitIme(false)
                scenario.onActivity { assertEquals(RemoteKeyboardTab.SHORTCUTS, state.keyboardTab) }
                swipeAboveTabs()
                tap("电脑键盘")
                awaitIme(false)
                scenario.onActivity { assertEquals(RemoteKeyboardTab.PC, state.keyboardTab) }
                swipeAboveTabs()
                tap("输入法")
                checkKeyboardLayout()
                requireNotNull(device.findObject(By.desc("收起键盘"))).click()
                awaitIme(false)
                assertNotNull(device.wait(Until.findObject(By.text("键盘")), 5_000))
                device.waitForIdle()
                scenario.onActivity {
                    assertNull(state.keyboardTab)
                    assertEquals("打开、切换和点叉收起键盘的每一帧都应保持原视频位置和尺寸", setOf(initialVideo), frames)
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
