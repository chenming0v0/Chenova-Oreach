// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host

internal data class CapturedInputPoint(val x: Float, val y: Float)

/** 视频格式与系统确认的来源区域分别保存；revision 不代替授权 generation。 */
internal data class CaptureGeometry(
    val videoWidth: Int, val videoHeight: Int,
    val captureWidth: Int, val captureHeight: Int,
    val displayWidth: Int, val displayHeight: Int,
    val rotation: Int, val revision: Long,
    val defaultDisplayRequested: Boolean = true,
    val aspectFit: Boolean = false,
)

internal object DisplayInputGeometry {
    fun isMappable(sdk: Int, value: CaptureGeometry): Boolean = with(value) {
        if (videoWidth <= 1 || videoHeight <= 1 || captureWidth <= 0 || captureHeight <= 0 || displayWidth <= 0 || displayHeight <= 0) return false
        if (sdk >= 34 && !defaultDisplayRequested) return false
        return aspectFit || sdk >= 32 || captureWidth.toLong() * videoHeight == captureHeight.toLong() * videoWidth
    }

    fun mapVideoPoint(nx: Double, ny: Double, value: CaptureGeometry): CapturedInputPoint? = with(value) {
        if (!nx.isFinite() || !ny.isFinite() || nx !in 0.0..1.0 || ny !in 0.0..1.0 ||
            videoWidth <= 1 || videoHeight <= 1 || captureWidth <= 0 || captureHeight <= 0 ||
            displayWidth <= 0 || displayHeight <= 0) return null
        val scale = minOf(videoWidth.toDouble() / captureWidth, videoHeight.toDouble() / captureHeight)
        val offsetX = (videoWidth - captureWidth * scale) / 2.0
        val offsetY = (videoHeight - captureHeight * scale) / 2.0
        val sourceX = (nx * (videoWidth - 1) - offsetX) / scale
        val sourceY = (ny * (videoHeight - 1) - offsetY) / scale
        if (sourceX < 0.0 || sourceY < 0.0 || sourceX >= captureWidth || sourceY >= captureHeight) return null
        val mappedX = if (captureWidth == displayWidth) sourceX else sourceX * displayWidth.toDouble() / captureWidth
        val mappedY = if (captureHeight == displayHeight) sourceY else sourceY * displayHeight.toDouble() / captureHeight
        return CapturedInputPoint(
            mappedX.coerceIn(0.0, (displayWidth - 1).toDouble()).toFloat(),
            mappedY.coerceIn(0.0, (displayHeight - 1).toDouble()).toFloat(),
        )
    }
}
