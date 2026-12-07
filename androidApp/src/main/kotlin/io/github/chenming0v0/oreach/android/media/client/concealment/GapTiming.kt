// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client.concealment

/** 预测速度取远端两张快照的 PTS，启动和截止时间用手机的呈现时钟。 */
internal class GapTiming(fps: Int) {
    private val period = 1_000_000_000L / fps
    val lateNs = maxOf(12 * MS, period + maxOf(4 * MS, period / 3))

    fun pairNs(oldPtsUs: Long, newPtsUs: Long, shownIntervalNs: Long): Long {
        val ptsIntervalNs = (newPtsUs - oldPtsUs) * 1000L
        return if (shownIntervalNs in MS..MAX_PAIR_NS && ptsIntervalNs in MS..MAX_PAIR_NS) ptsIntervalNs else 0L
    }

    fun windowNs(pairNs: Long) = minOf(MAX_GAP_NS, 2 * pairNs)

    fun lead(realAgeNs: Long, silenceNs: Long, pairNs: Long): Float {
        if (pairNs <= 0 || silenceNs < lateNs || realAgeNs !in lateNs..windowNs(pairNs)) return 0f
        return realAgeNs.toFloat() / pairNs
    }

    companion object {
        const val MS = 1_000_000L
        const val MAX_GAP_NS = 100 * MS
        const val MAX_PAIR_NS = 160 * MS
        const val IDLE_SAMPLE_NS = 80 * MS
        const val ACTIVE_SAMPLE_NS = 30 * MS
        const val OUTPUT_STEP_NS = 16_666_667L
    }
}
