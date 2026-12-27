// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.view.MotionEvent
import kotlin.math.abs
import kotlin.math.hypot

/** 在鼠标指针模式区分双指缩放和平行滚动，同一对手指只选一次。 */
internal class PointerZoomGesture(
    private val viewport: VideoViewportTransform,
    private val touchSlop: Int,
    private val finishViewport: () -> Unit = {},
    private val applyViewport: () -> Unit,
) {
    private enum class Action { PENDING, VIEWPORT, SCROLL }

    private class Fingers(
        val first: Int, val second: Int,
        val centerX: Float, val centerY: Float,
        val anchor: VideoViewportTransform.PinchAnchor,
        var action: Action = Action.PENDING,
    )

    private var fingers: Fingers? = null
    private var ignoreRemaining = false
    private var scrolling = false

    fun reset() {
        fingers = null
        ignoreRemaining = false
        scrolling = false
    }

    /** 返回 true 时本地消费事件，其余事件交给原有触控板映射。 */
    fun consumes(event: MotionEvent, left: Int, top: Int): Boolean {
        if (event.actionMasked in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL)) {
            if (event.actionMasked != MotionEvent.ACTION_DOWN && fingers?.action == Action.VIEWPORT) finishViewport()
            reset()
            return false
        }
        // 滚动一旦开始，剩余单指和重新落下的第二指都交给滚动映射器。
        if (scrolling) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (ignoreRemaining || event.pointerCount != 2) return true
                val x1 = event.getX(0) - left
                val y1 = event.getY(0) - top
                val x2 = event.getX(1) - left
                val y2 = event.getY(1) - top
                fingers = viewport.beginPinch(x1, y1, x2, y2)?.let { anchor ->
                    Fingers(event.getPointerId(0), event.getPointerId(1), (x1 + x2) / 2f, (y1 + y2) / 2f, anchor)
                }
                // 映射器同时记录双指滚动起点，并释放此前由单指长按产生的拖动。
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val pair = fingers ?: return ignoreRemaining
                val id = event.getPointerId(event.actionIndex)
                if (id != pair.first && id != pair.second) return true
                if (pair.action == Action.VIEWPORT) finishViewport()
                fingers = null
                ignoreRemaining = true
            }
            MotionEvent.ACTION_MOVE -> {
                val pair = fingers ?: return ignoreRemaining
                val first = event.findPointerIndex(pair.first)
                val second = event.findPointerIndex(pair.second)
                if (first < 0 || second < 0) return true
                val x1 = event.getX(first) - left
                val y1 = event.getY(first) - top
                val x2 = event.getX(second) - left
                val y2 = event.getY(second) - top
                if (pair.action == Action.PENDING) {
                    val spread = abs(hypot(x2 - x1, y2 - y1) - pair.anchor.distance)
                    val travel = hypot((x1 + x2) / 2f - pair.centerX, (y1 + y2) / 2f - pair.centerY)
                    if (maxOf(spread, travel) < touchSlop) return true
                    pair.action = if (spread >= travel) Action.VIEWPORT else Action.SCROLL
                }
                if (pair.action == Action.SCROLL) { scrolling = true; return false }
                if (viewport.updatePinch(pair.anchor, x1, y1, x2, y2)) applyViewport()
                return true
            }
        }
        return false
    }
}
