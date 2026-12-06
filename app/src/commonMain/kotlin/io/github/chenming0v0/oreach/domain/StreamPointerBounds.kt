// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

/** 视频可自带黑边。归一化坐标以整帧为基准，允许落点只覆盖画面中的被控桌面。 */
class StreamPointerBounds(displayWidth: Int, displayHeight: Int, frameWidth: Int, frameHeight: Int) {
    private val scale = minOf(frameWidth.toFloat() / displayWidth, frameHeight.toFloat() / displayHeight)
    val left = ((frameWidth - displayWidth * scale) * 0.5f / (frameWidth - 1).coerceAtLeast(1)).coerceIn(0f, 0.5f)
    val top = ((frameHeight - displayHeight * scale) * 0.5f / (frameHeight - 1).coerceAtLeast(1)).coerceIn(0f, 0.5f)
    val right = 1f - left
    val bottom = 1f - top

    fun contains(x: Float, y: Float) = x in left..right && y in top..bottom
}
