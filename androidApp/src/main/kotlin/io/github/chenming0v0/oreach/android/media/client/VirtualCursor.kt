// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import io.github.chenming0v0.oreach.domain.StreamPointerBounds

/** 保存远端帧中的归一化热点；缩放后由视图按原屏幕位置回算，移动时沿用该热点。 */
internal class VirtualCursor {
    var x = 0.5f
        private set
    var y = 0.5f
        private set
    var visible = false
        private set
    var onChange: (() -> Unit)? = null

    var bounds = StreamPointerBounds(1, 1, 1, 1)
    fun screenX(left: Float, width: Float) = left + x * (width - 1f)
    fun screenY(top: Float, height: Float) = top + y * (height - 1f)

    fun move(dx: Float, dy: Float, frameWidth: Float, frameHeight: Float) {
        show(x + dx / (frameWidth - 1f).coerceAtLeast(1f), y + dy / (frameHeight - 1f).coerceAtLeast(1f))
    }
    fun show(x: Float = this.x, y: Float = this.y) {
        val nextX = x.coerceIn(bounds.left, bounds.right)
        val nextY = y.coerceIn(bounds.top, bounds.bottom)
        if (visible && this.x == nextX && this.y == nextY) return
        this.x = nextX
        this.y = nextY
        visible = true
        onChange?.invoke()
    }

    fun hide() {
        if (!visible) return
        visible = false
        onChange?.invoke()
    }

    fun reset() {
        hide()
        x = 0.5f
        y = 0.5f
    }
}
