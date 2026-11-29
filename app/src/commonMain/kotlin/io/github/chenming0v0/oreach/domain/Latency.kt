// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlin.math.roundToLong

enum class LatencyTarget(val label: String) { Server("到服务器 · HTTPS 请求"), Device("到设备 · 加密 RTT") }

/** 时间使用 Unix 毫秒；设备探测同时绑定会话，避免重连后沿用旧值。 */
data class LatencySample(
    val target: LatencyTarget,
    val targetId: String,
    val measuredAt: Long,
    val milliseconds: Double? = null,
    val reachable: Boolean = true,
    val sessionId: String? = null,
    val routeId: String? = null,
    val measurementState: String? = null,
) {
    init { require(milliseconds == null || (milliseconds.isFinite() && milliseconds >= 0)) }
    fun stale(now: Long): Boolean = measurementState == "stale" || now < measuredAt || now - measuredAt > 30_000
    fun label(now: Long): String = when {
        reachable && milliseconds == null -> "待测速"
        stale(now) -> if (reachable && milliseconds != null) "${value()} ms · 已过期" else "不可达 · 已过期"
        !reachable -> "不可达"
        milliseconds == null -> "待测速"
        else -> "${value()} ms"
    }
    private fun value(): Double = ((milliseconds ?: 0.0) * 100).roundToLong() / 100.0
}
