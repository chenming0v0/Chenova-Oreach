// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.privileges

/** 只增删自己的组件；短类名与完整类名指向同一服务。 */
internal object AccessibilityServiceList {
    private fun normalized(value: String): String {
        val parts = value.split('/', limit = 2)
        if (parts.size != 2) return value
        return parts[0] + "/" + if (parts[1].startsWith('.')) parts[0] + parts[1] else parts[1]
    }
    fun contains(value: String, component: String) = value.split(':').any { normalized(it) == normalized(component) }
    fun update(value: String, component: String, enabled: Boolean): String {
        val entries = value.split(':').filter { it.isNotEmpty() }.toMutableList()
        if (enabled) {
            if (!contains(value, component)) entries.add(component)
        } else entries.removeAll { normalized(it) == normalized(component) }
        return entries.joinToString(":")
    }
}

/** 给系统绑定留出时间；连续失败最多每分钟恢复一次。 */
internal class AccessibilityRecoveryPolicy {
    enum class Action { NONE, ENABLE, REBIND }
    private var missingSince: Long? = null
    private var retryAfter = 0L
    fun next(enabledInSettings: Boolean, connected: Boolean, now: Long): Action {
        if (connected) { missingSince = null; return Action.NONE }
        if (now < retryAfter) return Action.NONE
        if (!enabledInSettings) { retryAfter = now + 60_000; return Action.ENABLE }
        val since = missingSince ?: now.also { missingSince = it }
        if (now - since < 10_000) return Action.NONE
        missingSince = null; retryAfter = now + 60_000
        return Action.REBIND
    }
    fun settingsChanged() { retryAfter = 0 }
}
