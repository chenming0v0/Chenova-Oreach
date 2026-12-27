// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

internal const val DEFAULT_VIDEO_HORIZONTAL_OFFSET_PX = -20

/** 以完整视图中心为基准偏移，并让画面保持在挖孔安全边界内；单位为物理像素。 */
internal fun centeredVideoHorizontalInsets(
    cutoutLeft: Int,
    cutoutRight: Int,
    offsetPx: Int = DEFAULT_VIDEO_HORIZONTAL_OFFSET_PX,
): Pair<Int, Int> {
    // 两侧留白之差固定为偏移的两倍，单侧挖孔不会再推歪画面中心。
    val symmetricInset = maxOf(cutoutLeft - offsetPx, cutoutRight + offsetPx, kotlin.math.abs(offsetPx))
    return symmetricInset + offsetPx to symmetricInset - offsetPx
}
