// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client.concealment

/** 用已完成的 GPU 工作计时；降档快、恢复慢，避免持续丢帧时反复升降。 */
internal class GapBudget {
    private val levels = intArrayOf(160, 240, 320)
    private var level = 0
    private var cheapPairs = 0
    private var retryAt = 0L
    private var costNs = 0L
    private var failures = 0
    val exhausted get() = failures >= 3
    val longSide get() = levels[level]
    val sampleNs get() = maxOf(40 * GapTiming.MS, costNs * 6)
    val outputNs get() = if (level == 0) 33_333_333L else 16_666_667L
    fun allowed(now: Long, hot: Boolean) = !hot && !exhausted && now >= retryAt
    fun completed(elapsed: Long, now: Long) {
        if (elapsed < 6 * GapTiming.MS) failures = 0
        costNs = if (costNs == 0L) elapsed else (costNs * 3 + elapsed) / 4
        if (elapsed > 10 * GapTiming.MS) {
            cheapPairs = 0
            if (level > 0) level-- else { failures++; retryAt = now + 3_000 * GapTiming.MS }
        } else if (elapsed < 3 * GapTiming.MS && ++cheapPairs >= 24) {
            if (level < levels.lastIndex) level++
            cheapPairs = 0
        } else if (elapsed >= 3 * GapTiming.MS) cheapPairs = 0
    }
}
