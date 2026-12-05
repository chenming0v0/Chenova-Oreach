// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.graphics.RectF
import kotlin.math.hypot
import kotlin.math.max

/** 对已定向的视频帧做等比适配、以双指焦点为锚的缩放和平移。 */
internal class VideoViewportTransform {
    data class PinchAnchor internal constructor(
        val zoom: Float,
        val distance: Float,
        val sourceX: Float,
        val sourceY: Float,
    )

    var mode = io.github.chenming0v0.oreach.ui.session.RemoteDisplayMode.FIT
    private var viewportWidth = 0
    private var viewportHeight = 0
    private var videoWidth = 0
    private var videoHeight = 0
    private var base = RectF()
    var zoom: Float = 1f
        private set
    var panX: Float = 0f
        private set
    var panY: Float = 0f
        private set

    fun configure(viewWidth: Int, viewHeight: Int, frameWidth: Int, frameHeight: Int): Boolean {
        require(frameWidth in 1..32767 && frameHeight in 1..32767)
        if (viewWidth <= 0 || viewHeight <= 0) return false
        val scale = when (mode) {
            io.github.chenming0v0.oreach.ui.session.RemoteDisplayMode.FIT -> minOf(viewWidth.toFloat() / frameWidth, viewHeight.toFloat() / frameHeight)
            io.github.chenming0v0.oreach.ui.session.RemoteDisplayMode.FILL -> maxOf(viewWidth.toFloat() / frameWidth, viewHeight.toFloat() / frameHeight)
            io.github.chenming0v0.oreach.ui.session.RemoteDisplayMode.ACTUAL -> 1f
        }
        val width = max(1, (frameWidth * scale).toInt())
        val height = max(1, (frameHeight * scale).toInt())
        val left = (viewWidth - width) / 2
        val top = (viewHeight - height) / 2
        val next = RectF(left.toFloat(), top.toFloat(), (left + width).toFloat(), (top + height).toFloat())
        val changed = viewportWidth != viewWidth || viewportHeight != viewHeight ||
            videoWidth != frameWidth || videoHeight != frameHeight || base != next
        if (changed) {
            viewportWidth = viewWidth; viewportHeight = viewHeight
            videoWidth = frameWidth; videoHeight = frameHeight
            base = next
            reset()
        }
        return changed
    }

    fun baseRect(): RectF = RectF(base)

    fun displayRect(): RectF {
        if (base.isEmpty) return RectF()
        val centerX = viewportWidth / 2f
        val centerY = viewportHeight / 2f
        return RectF(
            centerX + panX + zoom * (base.left - centerX),
            centerY + panY + zoom * (base.top - centerY),
            centerX + panX + zoom * (base.right - centerX),
            centerY + panY + zoom * (base.bottom - centerY),
        )
    }

    fun beginPinch(x1: Float, y1: Float, x2: Float, y2: Float): PinchAnchor? {
        val distance = distance(x1, y1, x2, y2)
        if (distance < 1f || base.isEmpty) return null
        val focusX = (x1 + x2) / 2f
        val focusY = (y1 + y2) / 2f
        val centerX = viewportWidth / 2f
        val centerY = viewportHeight / 2f
        return PinchAnchor(zoom, distance,
            centerX + (focusX - centerX - panX) / zoom,
            centerY + (focusY - centerY - panY) / zoom)
    }

    fun updatePinch(anchor: PinchAnchor, x1: Float, y1: Float, x2: Float, y2: Float): Boolean {
        val distance = distance(x1, y1, x2, y2)
        if (distance < 1f || base.isEmpty) return false
        val nextZoom = (anchor.zoom * distance / anchor.distance).coerceIn(1f, 4f)
        val focusX = (x1 + x2) / 2f
        val focusY = (y1 + y2) / 2f
        val centerX = viewportWidth / 2f
        val centerY = viewportHeight / 2f
        zoom = nextZoom
        if (zoom <= 1f) {
            zoom = 1f; panX = 0f; panY = 0f
        } else {
            val wantedX = focusX - centerX - zoom * (anchor.sourceX - centerX)
            val wantedY = focusY - centerY - zoom * (anchor.sourceY - centerY)
            panX = wantedX.coerceIn(-maxPanX(), maxPanX())
            panY = wantedY.coerceIn(-maxPanY(), maxPanY())
        }
        return true
    }

    fun reset() { zoom = 1f; panX = 0f; panY = 0f }


    private fun maxPanX() = max(0f, (base.width() * zoom - viewportWidth) / 2f)
    private fun maxPanY() = max(0f, (base.height() * zoom - viewportHeight) / 2f)
    private fun distance(x1: Float, y1: Float, x2: Float, y2: Float) =
        hypot((x2 - x1).toDouble(), (y2 - y1).toDouble()).toFloat()
}
