// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host

import android.os.SystemClock
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

/** 云端 Compose 页面逐屏查找，不把缺失滚动事件当作已经到达页面末尾。 */
internal object CloudUiScroll {
    private const val MAX_SWIPES = 30
    private const val SETTLE_MS = 300L

    /** 文字的enabled不能代表Button可用；沿途禁用节点不能越过。 */
    fun clickable(node: UiObject2?): UiObject2? {
        return try {
            var current = node
            var target: UiObject2? = null
            while (current != null) {
                if (!current.isEnabled) return null
                if (target == null && current.isClickable) target = current
                current = current.parent
            }
            target
        } catch (_: StaleObjectException) { null }
    }

    fun find(device: UiDevice, packageName: String, selector: BySelector, timeoutMs: Long = 10_000): UiObject2? {
        val started = SystemClock.elapsedRealtime()
        val deadline = started + timeoutMs
        fun remaining() = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0)
        device.wait(Until.findObject(selector), minOf(SETTLE_MS, remaining()))?.let { return it }
        // 先向下找后续内容，再向上找之前的控件；每次滑动后重新读取节点。
        for (forward in listOf(true, false)) {
            // 两个方向共享总时限；缺失弹窗不会拖过host等待并丢失失败现场。
            val directionDeadline = if (forward) started + timeoutMs / 2 else deadline
            for (swipe in 0 until MAX_SWIPES) {
                if (SystemClock.elapsedRealtime() >= directionDeadline) break
                val bounds = device.findObject(By.pkg(packageName).scrollable(true))?.visibleBounds ?: return null
                if (bounds.width() <= 0 || bounds.height() <= 0) return null
                // 沿页面内侧边缘滑动，避开中间的文本输入框与控件。
                val x = bounds.left + bounds.width() / 20
                val top = bounds.top + bounds.height() / 5
                val bottom = bounds.bottom - bounds.height() / 5
                check(device.swipe(x, if (forward) bottom else top, x, if (forward) top else bottom, 30)) {
                    "云端测试页面滑动注入失败"
                }
                device.wait(Until.findObject(selector), minOf(SETTLE_MS, remaining()))?.let { return it }
            }
        }
        return null
    }
}
