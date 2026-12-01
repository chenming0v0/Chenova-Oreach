// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host

/** 只在内存比较布局，不将页面文本、账号或节点原文写入诊断。 */
internal data class CloudSearchViewport(
    val bounds: List<Int>,
    val candidates: List<List<Int>>,
    val layout: List<String>,
    val complete: Boolean,
    val registeredControls: Int,
    val panelVisible: Boolean,
    val emptyControlsVisible: Boolean,
)

internal data class CloudSearchObservation<T>(
    val target: T? = null,
    val targetPresent: Boolean = false,
    val viewport: CloudSearchViewport? = null,
)

internal interface CloudSearchDriver<T> {
    fun now(): Long
    fun observe(deadline: Long): CloudSearchObservation<T>
    fun swipe(viewport: CloudSearchViewport, forward: Boolean, alternateLane: Boolean, deadline: Long): Boolean
    fun pause(durationMs: Long)
    fun record(stage: String, durationMs: Long, observation: CloudSearchObservation<T>?,
               forward: Boolean, changed: Boolean? = null)
}

/** 一个时限内完成定位；只有真实无进展才反向，不因时间过半抹掉下探进度。 */
internal object CloudUiSearch {
    const val SWIPE_MS = 180L
    const val SETTLE_MS = 300L
    private const val SWIPE_RESERVE_MS = SWIPE_MS + SETTLE_MS + 100L
    private const val POLL_MS = 100L

    fun <T> find(driver: CloudSearchDriver<T>, timeoutMs: Long, allowScroll: Boolean): T? {
        val deadline = driver.now() + timeoutMs
        var forward = true
        var stationary = 0
        var previous: CloudSearchViewport? = null
        while (driver.now() < deadline) {
            val started = driver.now()
            val observation = driver.observe(deadline)
            val viewport = observation.viewport
            val before = previous
            val changed = if (before != null && viewport != null && before.complete && viewport.complete &&
                before.bounds == viewport.bounds) before.layout != viewport.layout else null
            driver.record("lookup", driver.now() - started, observation, forward, changed)
            // 恰好在截止时返回的有效命中仍应被消费，不能再开一个零预算等待。
            if (driver.now() > deadline) break
            observation.target?.let {
                driver.record("found", 0, observation, forward)
                return it
            }
            if (!allowScroll || observation.targetPresent || viewport == null || !viewport.complete) {
                previous = null
                stationary = 0
                driver.pause(minOf(POLL_MS, (deadline - driver.now()).coerceAtLeast(0)))
                continue
            }
            stationary = if (changed == false) stationary + 1 else 0
            if (stationary >= 2) {
                if (!forward) {
                    driver.record("exhausted", 0, observation, forward)
                    return null
                }
                forward = false
                stationary = 0
                driver.record("reverse_after_no_progress", 0, observation, forward)
            }
            previous = null
            if (deadline - driver.now() < SWIPE_RESERVE_MS) {
                driver.pause(minOf(POLL_MS, (deadline - driver.now()).coerceAtLeast(0)))
                continue
            }
            val swipeStarted = driver.now()
            val swiped = driver.swipe(viewport, forward, stationary == 1, deadline)
            driver.record(if (swiped) "swipe" else "container_invalid", driver.now() - swipeStarted,
                observation, forward)
            if (swiped) previous = viewport else stationary = 0
            driver.pause(minOf(SETTLE_MS, (deadline - driver.now()).coerceAtLeast(0)))
        }
        driver.record("deadline", 0, null, forward)
        return null
    }
}
