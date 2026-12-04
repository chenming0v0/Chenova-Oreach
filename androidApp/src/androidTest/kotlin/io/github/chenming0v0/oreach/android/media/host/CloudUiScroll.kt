// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host

import android.graphics.Rect
import android.os.SystemClock
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2

/** 云端Compose定位与真实手势；无滚动事件本身不能作为到达页面末尾的证据。 */
internal object CloudUiScroll {
    /** 文字的enabled不能代表Button可用；沿途禁用节点不能越过。 */
    fun clickable(node: UiObject2?, deadline: Long = Long.MAX_VALUE): UiObject2? {
        return try {
            var current = node
            var target: UiObject2? = null
            while (current != null) {
                if (SystemClock.elapsedRealtime() > deadline || !current.isEnabled) return null
                if (target == null && current.isClickable) target = current
                current = current.parent
            }
            target
        } catch (_: StaleObjectException) { null }
    }

    /** By查询和UiObject2属性都会隐式等idle；查找使用自己的deadline并负责稳定采样。 */
    fun <T> withoutIdleWait(action: () -> T): T {
        val config = Configurator.getInstance()
        val previous = config.waitForIdleTimeout
        config.setWaitForIdleTimeout(0L)
        return try { action() } finally { config.setWaitForIdleTimeout(previous) }
    }

    fun find(device: UiDevice, packageName: String, selector: BySelector, timeoutMs: Long = 10_000,
             requireClickable: Boolean = false, allowScroll: Boolean = true,
             attempt: Int = 0, hostListen: Boolean = false): UiObject2? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        val trace = CloudUiSearchTrace(timeoutMs, attempt, hostListen)
        try {
            return withoutIdleWait {
                CloudUiSearch.find(object : CloudSearchDriver<UiObject2> {
                    private var container: UiObject2? = null
                    override fun now() = SystemClock.elapsedRealtime()
                    override fun pause(durationMs: Long) { SystemClock.sleep(durationMs) }
                    override fun record(stage: String, durationMs: Long, observation: CloudSearchObservation<UiObject2>?,
                                        forward: Boolean, changed: Boolean?) {
                        trace.record(stage, durationMs, observation, forward, changed)
                    }
                    override fun observe(deadline: Long): CloudSearchObservation<UiObject2> {
                        container = null
                        return try {
                            val matches = device.findObjects(selector)
                            for (node in matches) {
                                if (now() >= deadline) return CloudSearchObservation(targetPresent = matches.isNotEmpty())
                                val target = if (requireClickable) clickable(node, deadline) else node
                                if (target != null && !target.visibleBounds.isEmpty) {
                                    return CloudSearchObservation(target = target, targetPresent = true)
                                }
                            }
                            if (matches.isNotEmpty() || !allowScroll || now() >= deadline) {
                                return CloudSearchObservation(targetPresent = matches.isNotEmpty())
                            }
                            val candidates = mutableListOf<Pair<UiObject2, Rect>>()
                            for (node in device.findObjects(By.pkg(packageName).scrollable(true))) {
                                if (now() >= deadline) return CloudSearchObservation()
                                val rect = node.visibleBounds
                                if (!rect.isEmpty) candidates.add(node to rect)
                            }
                            // 主页面优先于内层文本框/小列表；每轮重新取节点，不沿用失效容器。
                            val selected = candidates.maxByOrNull { (_, rect) -> rect.width().toLong() * rect.height() }
                                ?: return CloudSearchObservation()
                            container = selected.first
                            val bounds = candidates.map { (_, rect) -> listOf(rect.left, rect.top, rect.right, rect.bottom) }
                            CloudSearchObservation(viewport = sampleSearchViewport(packageName, selected.second, bounds, deadline))
                        } catch (_: StaleObjectException) { CloudSearchObservation() }
                    }
                    override fun swipe(viewport: CloudSearchViewport, forward: Boolean,
                                       alternateLane: Boolean, deadline: Long): Boolean {
                        return try {
                            val node = container ?: return false
                            val rect = node.visibleBounds
                            if (listOf(rect.left, rect.top, rect.right, rect.bottom) != viewport.bounds ||
                                rect.width() < 4 || rect.height() < 4 ||
                                deadline - now() < CloudUiSearch.SWIPE_MS + CloudUiSearch.SETTLE_MS + 100L) return false
                            val lane = if (alternateLane) rect.width() / 2 else rect.width() / 5
                            val marginY = rect.height() / 5
                            node.setGestureMargins(lane, marginY, rect.width() - lane - 1, marginY)
                            val speed = ((rect.height() - 2 * marginY) * 1000L / CloudUiSearch.SWIPE_MS).toInt().coerceAtLeast(1)
                            // UiObject2使用异步事件注入；不用UiDevice逐点同步注入或scroll的固定1秒等待。
                            val x = rect.left + lane
                            val top = rect.top + marginY
                            val bottom = rect.bottom - marginY
                            trace.gesture(listOf(x, if (forward) bottom else top, x, if (forward) top else bottom), forward)
                            node.swipe(if (forward) Direction.UP else Direction.DOWN, 1f, speed)
                            true
                        } catch (_: StaleObjectException) { false }
                    }
                }, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0), allowScroll)
            }
        } finally { trace.close() }
    }
}
