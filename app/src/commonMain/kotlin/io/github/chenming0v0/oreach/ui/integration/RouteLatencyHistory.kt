// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.LatencyTarget

internal class RouteLatencyHistory {
    private data class SeriesKey(
        val profile: String,
        val device: String?,
        val path: String,
        val target: LatencyTarget,
        val measurementTarget: String,
    )

    private val series = linkedMapOf<SeriesKey, List<Pair<Long, Int>>>()

    fun record(snapshot: UiSnapshot) {
        snapshot.projectLines().filter { it.usable }.forEach { line ->
            val key = line.seriesKey() ?: return@forEach
            val value = line.milliseconds ?: return@forEach
            val measuredAt = line.sample?.measuredAt ?: return@forEach
            val previous = series[key].orEmpty()
            if (previous.lastOrNull()?.first?.let { it >= measuredAt } == true) return@forEach
            series.remove(key)
            series[key] = (previous + (measuredAt to value)).takeLast(16)
            if (series.size > 32) series.remove(series.keys.first())
        }
    }

    fun values(snapshot: UiSnapshot, routeId: String): List<Int> = snapshot.projectLines().firstOrNull { it.route.id == routeId }
        ?.seriesKey()?.let { series[it]?.map { sample -> sample.second } }.orEmpty()

    private fun UiLine.seriesKey(): SeriesKey? = sample?.let {
        SeriesKey(sourceKey, route.targetDeviceId, route.path, it.target, it.targetId)
    }
}
