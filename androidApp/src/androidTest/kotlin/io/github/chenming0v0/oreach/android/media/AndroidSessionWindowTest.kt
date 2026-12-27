// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.chenming0v0.oreach.android.MainActivity
import io.github.chenming0v0.oreach.android.OreachApplication
import io.github.chenming0v0.oreach.android.media.app.FormalMediaEvidence
import io.github.chenming0v0.oreach.domain.MediaTarget
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AndroidSessionWindowTest {
    @Test fun keyboardAndTransientBarsOnlyPadTheRootOutsideTheSession() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val root = activity.root()
                val presentation = activity.sessionWindow
                val status = WindowInsetsCompat.Type.statusBars()
                val navigation = WindowInsetsCompat.Type.navigationBars()
                val ime = WindowInsetsCompat.Type.ime()
                fun dispatch(keyboard: Int): Insets {
                    val insets = WindowInsetsCompat.Builder()
                        .setInsets(status, Insets.of(0, 40, 0, 0)).setVisible(status, true)
                        .setInsets(navigation, Insets.of(36, 0, 0, 24)).setVisible(navigation, true)
                        .setInsets(ime, Insets.of(0, 0, 0, keyboard)).setVisible(ime, keyboard > 0).build()
                    ViewCompat.dispatchApplyWindowInsets(root, insets)
                    return Insets.of(root.paddingLeft, root.paddingTop, root.paddingRight, root.paddingBottom)
                }
                assertEquals(Insets.of(36, 40, 0, 24), dispatch(0))
                assertEquals(Insets.of(36, 40, 0, 240), dispatch(240))
                val leave = activity.enterRemoteSession()
                assertEquals(Insets.NONE, dispatch(0))
                assertEquals(Insets.NONE, dispatch(240))
                assertEquals(Insets.NONE, dispatch(0))
                presentation.pictureInPictureChanged(true)
                assertEquals(Insets.NONE, dispatch(240))
                presentation.pictureInPictureChanged(false)
                leave()
                assertEquals(Insets.of(36, 40, 0, 24), dispatch(0))
            }
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 30)
    @Test fun imeAnimationReachesTheOverlayWhileTheSessionKeepsItsFullHeight() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val root = activity.root() as ViewGroup
                val leave = activity.enterRemoteSession()
                val ime = WindowInsetsCompat.Type.ime()
                val childHeights = mutableListOf<Int>()
                val probe = View(activity)
                root.addView(probe)
                probe.setWindowInsetsAnimationCallback(object : android.view.WindowInsetsAnimation.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
                    override fun onProgress(insets: android.view.WindowInsets, runningAnimations: MutableList<android.view.WindowInsetsAnimation>): android.view.WindowInsets {
                        childHeights += insets.getInsets(ime).bottom
                        return insets
                    }
                })
                fun insets(height: Int) = WindowInsetsCompat.Builder()
                    .setInsets(ime, Insets.of(0, 0, 0, height)).setVisible(ime, height > 0).build()
                fun layout() {
                    root.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(576, View.MeasureSpec.EXACTLY))
                    root.layout(0, 0, 1280, 576)
                }
                fun animate(from: Int, to: Int) {
                    val animation = android.view.WindowInsetsAnimation(ime, null, 200)
                    ViewCompat.dispatchApplyWindowInsets(root, insets(from))
                    root.dispatchWindowInsetsAnimationPrepare(animation)
                    ViewCompat.dispatchApplyWindowInsets(root, insets(to))
                    assertEquals(0, root.paddingBottom)
                    root.dispatchWindowInsetsAnimationStart(animation, android.view.WindowInsetsAnimation.Bounds(
                        android.graphics.Insets.NONE, android.graphics.Insets.of(0, 0, 0, 240)))
                    for (height in listOf(from, 120, to)) {
                        root.dispatchWindowInsetsAnimationProgress(requireNotNull(insets(height).toWindowInsets()), listOf(animation))
                        layout()
                        assertEquals(0, root.paddingBottom)
                        assertEquals("键盘动画期间媒体区应始终占满整屏", 576, root.getChildAt(0).height)
                    }
                    root.dispatchWindowInsetsAnimationEnd(animation)
                    assertEquals(0, root.paddingBottom)
                }
                try {
                    animate(0, 240)
                    animate(240, 0)
                    assertEquals(listOf(0, 120, 240, 240, 120, 0), childHeights)
                } finally {
                    root.removeView(probe)
                    leave()
                }
            }
        }
    }

    @Test fun sameActivityRestoresImmersionOnResumeAndShowsSystemBarsAfterLeaving() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var leave: () -> Unit
            scenario.onActivity { leave = it.enterRemoteSession() }
            scenario.awaitBars(visible = false)
            scenario.moveToState(Lifecycle.State.STARTED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            scenario.awaitBars(visible = false)
            scenario.onActivity { leave() }
            scenario.awaitBars(visible = true)
        }
    }

    @Test fun selectedFullscreenSurvivesPauseUntilThisSessionEnds() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OreachApplication
        val port = app.mediaPort
        // 只替代媒体目标快照，保留正式全屏按钮调用的平台入口和 Activity 生命周期。
        @Suppress("UNCHECKED_CAST")
        val playback = FormalMediaEvidence.field(app.media, "mutable") as MutableStateFlow<MediaUiState>
        val target = MediaTarget(73u, 5u)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val previous = playback.value
            check(previous.authorization == null && previous.mediaId == 0L)
            lateinit var leave: () -> Unit
            try {
                scenario.onActivity { activity ->
                    leave = activity.enterRemoteSession()
                    playback.update { it.copy(phase = "streaming", mediaId = 73, generation = 5) }
                    runBlocking { port.setFullscreen(target, true) }
                }
                scenario.awaitBars(visible = false)
                scenario.moveToState(Lifecycle.State.STARTED)
                assertFalse(port.state.value.fullscreenAvailable)
                assertTrue(port.state.value.fullscreen)
                scenario.moveToState(Lifecycle.State.RESUMED)
                scenario.awaitBars(visible = false)
                assertTrue(port.state.value.fullscreenAvailable)
                assertTrue(port.state.value.fullscreen)
                scenario.onActivity { leave() }
                scenario.awaitBars(visible = true)
                assertFalse(port.state.value.fullscreen)
            } finally {
                playback.value = previous
            }
        }
    }

    private fun MainActivity.root(): View = findViewById<ViewGroup>(android.R.id.content).getChildAt(0)

    private fun ActivityScenario<MainActivity>.awaitBars(visible: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val deadline = android.os.SystemClock.uptimeMillis() + 5000
        do {
            var matches = false
            instrumentation.waitForIdleSync()
            onActivity { activity ->
                val insets = ViewCompat.getRootWindowInsets(activity.root()) ?: return@onActivity
                matches = activity.hasWindowFocus() && insets.isVisible(WindowInsetsCompat.Type.statusBars()) == visible &&
                    insets.isVisible(WindowInsetsCompat.Type.navigationBars()) == visible
            }
            if (matches) return
            android.os.SystemClock.sleep(32)
        } while (android.os.SystemClock.uptimeMillis() < deadline)
        fail("窗口未恢复预期的系统栏可见性：$visible")
    }
}
