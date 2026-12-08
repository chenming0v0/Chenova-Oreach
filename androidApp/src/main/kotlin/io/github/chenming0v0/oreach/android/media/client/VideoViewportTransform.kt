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

    class ReboundStart internal constructor(
        val zoom: Float, val panX: Float, val panY: Float,
        val targetZoom: Float, val targetPanX: Float, val targetPanY: Float,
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
    var bottomInset: Float = 0f
        private set

    /** 只扩展拖动余量，不重新适配视频尺寸。 */
    fun setBottomInset(value: Float): Boolean {
        val next = value.coerceIn(0f, viewportHeight.toFloat())
        if (bottomInset == next) return false
        bottomInset = next
        return true
    }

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
        if (resized || zoom <= 1f) reset() else {
            // 切换工具条时尽量保持用户已经拖到的位置。
            panX = (panX + oldCenterX - base.center.x).coerceIn(-maxPanX(), maxPanX())
            panY = panY.coerceIn(minPanY(), maxPanY())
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
        // 捏合时允许比初始画面再小一点，抬手后回弹。
        val nextZoom = (anchor.zoom * distance / anchor.distance).coerceIn(0.85f, 4f)
        val focusX = (x1 + x2) / 2f
        val focusY = (y1 + y2) / 2f
        val centerX = base.center.x
        val centerY = base.center.y
        zoom = nextZoom
        val wantedX = focusX - centerX - zoom * (anchor.sourceX - centerX)
        val wantedY = focusY - centerY - zoom * (anchor.sourceY - centerY)
        panX = wantedX.coerceIn(-maxPanX(), maxPanX())
        panY = wantedY.coerceIn(minPanY(), maxPanY())
        return true
    }

    /** 缩放时鼠标热点留在屏幕原位；必要时平移画面，让热点仍落在远端桌面内。 */
    fun containCursorAt(x: Float, y: Float, bounds: StreamPointerBounds) {
        // 到达初始比例后以画面复位为准，鼠标落点由输入映射器夹到桌面内。
        if (zoom <= 1f) return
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
        if (base.isEmpty || visible.isEmpty || zoom < 1f || (zoom == 1f && bottomInset == 0f)) return false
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

    /** 键盘打开时，最小比例的回弹终点也要让鼠标留在可见区域。 */
    fun keyboardRestingPanY(cursorY: Float, margin: Float): Float {
        val visibleHeight = viewportHeight - bottomInset
        if (bottomInset == 0f || visibleHeight <= 0f || base.isEmpty) return 0f
        val inset = minOf(margin, visibleHeight / 4f)
        val y = base.top + cursorY * (base.height - 1f)
        return y.coerceIn(inset, visibleHeight - inset) - y
    }

    fun beginRebound(restingPanY: Float = 0f): ReboundStart? {
        if (zoom > 1f) return null
        return reboundTo(1f, 0f, restingPanY)
    }

    /** 收回键盘余量时只修正越界位置，保留已经放大的比例和正常范围内的位置。 */
    fun beginBoundsRebound(): ReboundStart? {
        if (zoom <= 1f && bottomInset == 0f) return reboundTo(1f, 0f, 0f)
        val targetZoom = maxOf(1f, zoom)
        val maxX = base.width * targetZoom / 2f
        val maxY = base.height * targetZoom / 2f
        return reboundTo(targetZoom, panX.coerceIn(-maxX, maxX), panY.coerceIn(-maxY - bottomInset, maxY))
    }

    private fun reboundTo(targetZoom: Float, targetPanX: Float, targetPanY: Float): ReboundStart? {
        if (zoom == targetZoom && panX == targetPanX && panY == targetPanY) return null
        return ReboundStart(zoom, panX, panY, targetZoom, targetPanX, targetPanY)
    }

    fun updateRebound(start: ReboundStart, fraction: Float) {
        val remaining = 1f - fraction.coerceIn(0f, 1f)
        zoom = start.targetZoom + (start.zoom - start.targetZoom) * remaining
        panX = start.targetPanX + (start.panX - start.targetPanX) * remaining
        panY = start.targetPanY + (start.panY - start.targetPanY) * remaining
    }

    fun reset() { zoom = 1f; panX = 0f; panY = 0f }

    // 上下左右的画面边缘都能拖到操作区中心，四个方向都有黑边余量。
    private fun maxPanX() = base.width * zoom / 2f
    private fun maxPanY() = base.height * zoom / 2f
    private fun minPanY() = -maxPanY() - bottomInset
    private fun distance(x1: Float, y1: Float, x2: Float, y2: Float) =
        hypot((x2 - x1).toDouble(), (y2 - y1).toDouble()).toFloat()
}
