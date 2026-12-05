// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.os.SystemClock
import android.view.ViewGroup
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
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** 使用正式手机界面和原生编辑连接，验证软键盘与切换栏共享同一份窗口高度。 */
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
            scenario.onActivity { activity ->
                root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
                val compose = (root.getChildAt(0) as ViewGroup).getChildAt(0) as ComposeView
                val mapper = ClientInputMapper {}
                mapper.capabilities = ClientInputMapper.Capabilities(true, true, true, true, true, true, false)
                mapper.session(11, 3, true)
                media = AndroidMediaView(activity, {}, {}, mapper)
                val keymap = KeymapState()
                compose.setContent {
                    OreachTheme(dark = true, popupHost = false) {
                        PhoneRemoteScreen(state, keymap, mediaContent = { modifier, options ->
                            AndroidView(factory = { media }, modifier = modifier, update = {
                                it.setDirectTextInput(options.textInput, options.imeShowRequest)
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
                    if (visible) root.paddingBottom == insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                    else root.paddingBottom == 0 && !media.onCheckIsTextEditor()
            }
            fun tap(text: String) {
                device.waitForIdle()
                requireNotNull(device.wait(Until.findObject(By.text(text)), 5_000)) { "缺少按钮：$text" }.click()
                device.waitForIdle()
            }
            fun checkKeyboardLayout() {
                awaitIme(true)
                val close = requireNotNull(device.wait(Until.findObject(By.desc("收起键盘")), 5_000))
                val bounds = close.visibleBounds
                scenario.onActivity {
                    val position = IntArray(2).also(root::getLocationOnScreen)
                    val keyboardTop = position[1] + root.height - root.paddingBottom
                    assertTrue("切换栏应贴住软键盘上沿：$bounds / $keyboardTop", abs(bounds.bottom - keyboardTop) <= 2)
                    assertTrue("媒体区加切换栏应只扣一次键盘高度", abs(media.height + bounds.height() - (root.height - root.paddingBottom)) <= 2)
                    assertTrue("键盘上方仍应保留媒体区", media.height > 0)
                    assertTrue(media.onCheckIsTextEditor())
                }
                for (label in listOf("输入法", "快捷键", "电脑键盘")) assertNotNull(device.findObject(By.text(label)))
                assertFalse(device.hasObject(By.text("编辑后发送")))
            }
            try {
                awaitState("远控界面未准备好") { media.isAttachedToWindow && media.width > media.height && media.hasWindowFocus() }
                tap("键盘")
                checkKeyboardLayout()
                // 仅在人工回归请求时保存截图，不改变正式界面的行为。
                if (InstrumentationRegistry.getArguments().getString("captureIme") == "true") {
                    assertTrue(device.takeScreenshot(File(instrumentation.targetContext.getExternalFilesDir(null), "ime-layout.png")))
                }
                tap("快捷键")
                awaitIme(false)
                scenario.onActivity { assertEquals(RemoteKeyboardTab.SHORTCUTS, state.keyboardTab) }
                tap("电脑键盘")
                awaitIme(false)
                scenario.onActivity { assertEquals(RemoteKeyboardTab.PC, state.keyboardTab) }
                tap("输入法")
                checkKeyboardLayout()
                requireNotNull(device.findObject(By.desc("收起键盘"))).click()
                awaitIme(false)
                awaitState("关闭键盘后媒体区没有恢复") { state.keyboardTab == null && media.height == root.height }
                assertNotNull(device.wait(Until.findObject(By.text("键盘")), 5_000))
            } finally {
                scenario.onActivity { media.setDirectTextInput(false); leave() }
            }
        }
    }
}
