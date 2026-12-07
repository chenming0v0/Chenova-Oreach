// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import android.view.View
import android.view.Window
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsAnimationCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** 每个 Activity 只管理自己的系统栏和根布局，播放区域始终使用同一份窗口状态。 */
internal class AndroidSessionWindow(window: Window, private val root: View, private val fullscreen: () -> Boolean) {
    private val bars = WindowInsetsCompat.Type.systemBars()
    private val ime = WindowInsetsCompat.Type.ime()
    private val controller = WindowInsetsControllerCompat(window, root)
    private var sessionVisible = false
    private var inPip = false
    private var imeVisible = false
    private var imeAnimating = false
    private var latestInsets: WindowInsetsCompat? = null
    var resumed = false
        private set
    private val immersive get() = sessionVisible || fullscreen()

    init {
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            latestInsets = insets
            // 动画开始前会先收到终点尺寸，等逐帧回调再改变布局。
            if (!imeAnimating) applyInsets(insets)
            childInsets(insets)
        }
        // 远控页的键盘浮层跟随系统动画；普通页面的避让仍由根布局处理。
        ViewCompat.setWindowInsetsAnimationCallback(root, object : WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
            override fun onPrepare(animation: WindowInsetsAnimationCompat) {
                if (animation.typeMask and ime != 0) imeAnimating = true
            }

            override fun onProgress(insets: WindowInsetsCompat, runningAnimations: MutableList<WindowInsetsAnimationCompat>): WindowInsetsCompat {
                applyInsets(insets)
                return childInsets(insets)
            }

            override fun onEnd(animation: WindowInsetsAnimationCompat) {
                if (animation.typeMask and ime != 0) {
                    imeAnimating = false
                    latestInsets?.let(::applyInsets)
                }
            }
        })
    }

    private fun childInsets(insets: WindowInsetsCompat) =
        if (sessionVisible && !inPip) insets else WindowInsetsCompat.CONSUMED

    private fun applyInsets(insets: WindowInsetsCompat) {
        val padding = when {
            sessionVisible || inPip -> Insets.NONE
            immersive -> insets.getInsets(ime)
            else -> insets.getInsets(bars or ime)
        }
        root.setPadding(padding.left, padding.top, padding.right, padding.bottom)
        val keyboardClosed = imeVisible && !insets.isVisible(ime)
        imeVisible = insets.isVisible(ime)
        if (keyboardClosed) root.post { restoreImmersiveBars() }
    }

    fun resume() {
        resumed = true
        refresh()
    }

    fun pause() {
        if (!resumed) return
        resumed = false
        if (!inPip) controller.show(bars)
    }

    fun setSessionVisible(visible: Boolean) {
        sessionVisible = visible
        refresh()
    }

    fun pictureInPictureChanged(active: Boolean) {
        inPip = active
        refresh()
    }

    fun restoreImmersiveBars() {
        if (resumed && immersive && !inPip && root.hasWindowFocus()) hideBars()
    }

    fun refresh() {
        if (resumed && !inPip) {
            if (immersive) hideBars() else controller.show(bars)
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun hideBars() {
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(bars)
    }
}
