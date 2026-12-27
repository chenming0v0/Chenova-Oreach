// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.capture

/** SurfaceControl 与输入映射使用相同的居中等比投影。 */
internal object MirrorViewport {
    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int)
    fun fit(sourceWidth: Int, sourceHeight: Int, width: Int, height: Int): Bounds {
        require(sourceWidth > 0 && sourceHeight > 0 && width > 0 && height > 0)
        val scale = minOf(width.toDouble() / sourceWidth, height.toDouble() / sourceHeight)
        val scaledWidth = (sourceWidth * scale).toInt().coerceAtLeast(1)
        val scaledHeight = (sourceHeight * scale).toInt().coerceAtLeast(1)
        val left = (width - scaledWidth) / 2
        val top = (height - scaledHeight) / 2
        return Bounds(left, top, left + scaledWidth, top + scaledHeight)
    }
}
