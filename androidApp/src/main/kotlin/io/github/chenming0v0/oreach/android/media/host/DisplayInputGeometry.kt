// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host

import android.graphics.PointF

/** 将720p视频坐标映射到当前默认显示；黑边和无法确认的捕获区域不产生输入。 */
internal object DisplayInputGeometry {
    const val VIDEO_WIDTH = 1280
    const val VIDEO_HEIGHT = 720

    fun isMappable(
        sdk: Int,
        captureWidth: Int,
        captureHeight: Int,
        displayWidth: Int,
        displayHeight: Int,
        defaultDisplayRequested: Boolean,
    ): Boolean {
        if (captureWidth <= 0 || captureHeight <= 0 || displayWidth <= 0 || displayHeight <= 0) return false
        if (captureWidth != displayWidth || captureHeight != displayHeight) return false
        if (sdk >= 34 && !defaultDisplayRequested) return false
        return sdk >= 32 || captureWidth.toLong() * VIDEO_HEIGHT == captureHeight.toLong() * VIDEO_WIDTH
    }

    fun mapVideoPoint(nx: Double, ny: Double, displayWidth: Int, displayHeight: Int): PointF? {
        if (!nx.isFinite() || !ny.isFinite() || nx !in 0.0..1.0 || ny !in 0.0..1.0 ||
            displayWidth <= 0 || displayHeight <= 0
        ) return null
        val scale = minOf(VIDEO_WIDTH.toDouble() / displayWidth, VIDEO_HEIGHT.toDouble() / displayHeight)
        val offsetX = (VIDEO_WIDTH - displayWidth * scale) / 2.0
        val offsetY = (VIDEO_HEIGHT - displayHeight * scale) / 2.0
        val videoX = nx * (VIDEO_WIDTH - 1)
        val videoY = ny * (VIDEO_HEIGHT - 1)
        val sourceX = (videoX - offsetX) / scale
        val sourceY = (videoY - offsetY) / scale
        if (sourceX < 0.0 || sourceY < 0.0 || sourceX >= displayWidth || sourceY >= displayHeight) return null
        return PointF(
            sourceX.coerceAtMost((displayWidth - 1).toDouble()).toFloat(),
            sourceY.coerceAtMost((displayHeight - 1).toDouble()).toFloat(),
        )
    }
}
