// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import androidx.compose.ui.geometry.Rect
import io.github.chenming0v0.oreach.domain.StreamPointerBounds
import io.github.chenming0v0.oreach.ui.session.RemoteDisplayMode
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** 对已定向的视频帧做等比适配、以双指焦点为锚的缩放和平移。 */
internal class VideoViewportTransform {
    data class PinchAnchor internal constructor(
        val zoom: Float,
        val distance: Float,
        val sourceX: Float,
        val sourceY: Float,
    )

    var mode = RemoteDisplayMode.FIT
    private var viewportWidth = 0
    private var viewportHeight = 0
    private var videoWidth = 0
    private var videoHeight = 0
    var base = Rect.Zero
        private set
    var zoom: Float = 1f
        private set
    var panX: Float = 0f
        private set
    var panY: Float = 0f
        private set

    fun configure(viewWidth: Int, viewHeight: Int, frameWidth: Int, frameHeight: Int,
        centerX: Float = viewWidth / 2f, fitToHeight: Boolean = false): Boolean {
        require(frameWidth in 1..32767 && frameHeight in 1..32767)
        if (viewWidth <= 0 || viewHeight <= 0) return false
        val heightScale = viewHeight.toFloat() / frameHeight
        val scale = when (mode) {
            // 工具条覆盖在画面上。按高度适配时允许视频越过工具条边缘。
            RemoteDisplayMode.FIT -> if (fitToHeight) heightScale else {
                val centeredWidth = 2f * minOf(centerX, viewWidth - centerX)
                minOf(centeredWidth / frameWidth, heightScale)
            }
            RemoteDisplayMode.FILL -> maxOf(viewWidth.toFloat() / frameWidth, heightScale)
            RemoteDisplayMode.ACTUAL -> 1f
        }
        val width = max(1, (frameWidth * scale).toInt())
        val height = max(1, (frameHeight * scale).toInt())
        val left = (centerX - width / 2f).roundToInt()
        val top = (viewHeight - height) / 2
        val next = Rect(left.toFloat(), top.toFloat(), (left + width).toFloat(), (top + height).toFloat())
        val resized = viewportWidth != viewWidth || viewportHeight != viewHeight ||
            videoWidth != frameWidth || videoHeight != frameHeight
        if (!resized && base == next) return false
        val oldCenterX = base.center.x
        viewportWidth = viewWidth; viewportHeight = viewHeight
        videoWidth = frameWidth; videoHeight = frameHeight
        base = next
        if (resized) reset() else if (zoom > 1f) {
            // 切换工具条时尽量保持用户已经拖到的位置。
            panX = (panX + oldCenterX - base.center.x).coerceIn(-maxPanX(), maxPanX())
            panY = panY.coerceIn(-maxPanY(), maxPanY())
        }
        return true
    }

    fun displayRect(): Rect {
        if (base.isEmpty) return Rect.Zero
        val centerX = base.center.x
        val centerY = base.center.y
        return Rect(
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
        val centerX = base.center.x
        val centerY = base.center.y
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
        val centerX = base.center.x
        val centerY = base.center.y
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

    /** 缩放时鼠标热点留在屏幕原位；必要时平移画面，让热点仍落在远端桌面内。 */
    fun containCursorAt(x: Float, y: Float, bounds: StreamPointerBounds) {
        val frame = displayRect()
        if (frame.isEmpty) return
        val left = frame.left + bounds.left * (frame.width - 1f)
        val right = frame.left + bounds.right * (frame.width - 1f)
        val top = frame.top + bounds.top * (frame.height - 1f)
        val bottom = frame.top + bounds.bottom * (frame.height - 1f)
        panX += x - x.coerceIn(left, right)
        panY += y - y.coerceIn(top, bottom)
    }

    /** 鼠标接近可见操作区边缘时，平移画面抵消超出部分，远端坐标保持连续。 */
    fun followCursor(x: Float, y: Float, visible: Rect, margin: Float): Boolean {
        if (base.isEmpty || visible.isEmpty || zoom <= 1f) return false
        val frame = displayRect()
        val screenX = frame.left + x * (frame.width - 1f)
        val screenY = frame.top + y * (frame.height - 1f)
        val insetX = minOf(margin, visible.width / 4f)
        val insetY = minOf(margin, visible.height / 4f)
        val dx = screenX.coerceIn(visible.left + insetX, visible.right - insetX) - screenX
        val dy = screenY.coerceIn(visible.top + insetY, visible.bottom - insetY) - screenY
        if (dx == 0f && dy == 0f) return false
        panX += dx; panY += dy
        return true
    }

    fun reset() { zoom = 1f; panX = 0f; panY = 0f }

    // 放大后，两侧边缘都能拖到操作区中心，此时另一半屏幕可露出黑边。
    private fun maxPanX() = base.width * zoom / 2f
    private fun maxPanY() = max(0f, (base.height * zoom - viewportHeight) / 2f)
    private fun distance(x1: Float, y1: Float, x2: Float, y2: Float) =
        hypot((x2 - x1).toDouble(), (y2 - y1).toDouble()).toFloat()
}
