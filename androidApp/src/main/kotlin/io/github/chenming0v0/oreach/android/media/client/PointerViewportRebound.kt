// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.animation.PathInterpolator

/** 捏合或收起键盘后的非线性回弹，动画始终从当前显示位置开始。 */
internal class PointerViewportRebound(
    private val viewport: VideoViewportTransform,
    private val restingPanY: () -> Float = { 0f },
    private val applyViewport: () -> Unit,
) {
    private var animator: ValueAnimator? = null

    fun start() = animate(viewport.beginRebound(restingPanY()))
    fun settleBounds() = animate(viewport.beginBoundsRebound())

    private fun animate(start: VideoViewportTransform.ReboundStart?) {
        cancel()
        if (start == null) return
        val animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 300L
            // 三次贝塞尔缓出：前段迅速回位，末段柔和减速，缩放和平移共用同一进度。
            interpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
            addUpdateListener {
                viewport.updateRebound(start, it.animatedValue as Float)
                applyViewport()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animator === animation) animator = null
                }
            })
        }
        animator = animation
        animation.start()
    }

    /** 新手势或界面切换先完成复位；键盘打开时保留指针跟随产生的正常平移。 */
    fun finish() {
        animator?.end()
        animator = null
        if (viewport.zoom == 1f && viewport.bottomInset > 0f) return
        val start = viewport.beginRebound(restingPanY()) ?: return
        viewport.updateRebound(start, 1f)
        applyViewport()
    }

    /** 键盘高度或鼠标位置变化时，从当前帧接手，避免旧动画覆盖新的平移。 */
    fun cancel() {
        animator?.cancel()
        animator = null
    }
}
