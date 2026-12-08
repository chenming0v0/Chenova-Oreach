// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client.concealment

/** 速度来自同一纹理的远端 PTS；局部时间只决定显示期限。 */
internal class GapTiming(fps: Int) {
    private val period = 1_000_000_000L / fps
    val lateNs = period + maxOf(4 * MS, period / 4)
    fun pairNs(oldPtsUs: Long, newPtsUs: Long, shownIntervalNs: Long): Long {
        val delta = (newPtsUs - oldPtsUs) * 1000L
        return if (shownIntervalNs in MS..MAX_PAIR_NS && delta in MS..MAX_PAIR_NS) delta else 0L
    }
    fun windowNs(pairNs: Long) = if (pairNs > 0) minOf(MAX_GAP_NS, period + minOf(pairNs, 2 * period)) else 0L
    fun lead(ageNs: Long, pairNs: Long): Float {
        val end = windowNs(pairNs)
        if (ageNs < lateNs || ageNs >= end || pairNs <= 0) return 0f
        // 越接近截止时间越减速；不把旧速度无限放大，也不把位移倒退回零。
        val coast = (ageNs - period).coerceAtLeast(0).toDouble()
        val horizon = (end - period).coerceAtLeast(1).toDouble()
        return ((period + coast - coast * coast / (2 * horizon)) / pairNs).toFloat().coerceAtMost(1.5f)
    }
    companion object {
        const val MS = 1_000_000L
        const val MAX_GAP_NS = 100 * MS
        const val MAX_PAIR_NS = 160 * MS
        const val IDLE_SAMPLE_NS = 80 * MS
    }
}
