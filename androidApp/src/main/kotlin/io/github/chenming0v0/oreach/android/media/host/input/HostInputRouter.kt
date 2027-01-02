// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.input

import io.github.chenming0v0.oreach.android.media.host.AccessibilityInputBridge
import io.github.chenming0v0.oreach.android.media.host.CaptureGeometry
import io.github.chenming0v0.oreach.android.media.host.RemoteAccessibilityService
import io.github.chenming0v0.oreach.android.privileges.AndroidPrivilegeManager
import org.json.JSONArray
import org.json.JSONObject

/** 后端在创建时固定；能力变化通过结束会话、重新连接生效。 */
internal class HostInputRouter(authorized: () -> Boolean, failure: (String) -> Unit) {
    private val selected = AndroidPrivilegeManager.inputKind()
    private val backend: HostInputBackend = AndroidPrivilegeManager.acquireInput()?.let {
        ShizukuInputBackend(it, authorized, failure, selected)
    } ?: AccessibilityBackend(selected == HostInputKind.ACCESSIBILITY, authorized, failure)
    val kind get() = backend.kind
    fun capabilities(available: Boolean) = kind.capabilities(available)
    fun permissions(): JSONArray = JSONArray().apply {
        put(JSONObject().put("name", "root").put("state", if (kind == HostInputKind.ROOT) "granted" else "not_required"))
        put(JSONObject().put("name", "shizuku").put("state", if (kind == HostInputKind.SHIZUKU) "granted" else "not_required"))
        put(JSONObject().put("name", "accessibility").put("state", if (kind == HostInputKind.ACCESSIBILITY) "granted" else "not_required"))
    }
    fun activate(media: Long, generation: Long, geometry: CaptureGeometry, enabled: Boolean) = backend.activate(media, generation, geometry, enabled)
    fun updateGeometry(media: Long, generation: Long, geometry: CaptureGeometry, enabled: Boolean) = backend.updateGeometry(media, generation, geometry, enabled)
    fun enqueue(media: Long, generation: Long, event: HostInputEvent) = backend.enqueue(media, generation, event)
    fun awaitReady() = backend.awaitReady()
    fun pauseAndJoin() = backend.pauseAndJoin()
    fun release() = backend.release()
    fun releaseAndJoin() = backend.releaseAndJoin()

    companion object {
        fun availableKind() = AndroidPrivilegeManager.inputKind()
    }
}

private class AccessibilityBackend(selected: Boolean, authorized: () -> Boolean, failure: (String) -> Unit) : HostInputBackend {
    override val kind = if (selected && RemoteAccessibilityService.current != null) HostInputKind.ACCESSIBILITY else HostInputKind.VIEW_ONLY
    private val input = AccessibilityInputBridge(authorized, failure)
    @Volatile private var winHeld = false
    @Volatile private var winUsedForCombo = false
    override fun activate(media: Long, generation: Long, geometry: CaptureGeometry, enabled: Boolean) = input.activate(media, generation, geometry, enabled && kind != HostInputKind.VIEW_ONLY)
    override fun updateGeometry(media: Long, generation: Long, geometry: CaptureGeometry, enabled: Boolean): Boolean {
        winHeld = false; winUsedForCombo = false
        return input.updateGeometry(media, generation, geometry, enabled && kind != HostInputKind.VIEW_ONLY)
    }
    override fun enqueue(media: Long, generation: Long, event: HostInputEvent): Boolean {
        if (kind == HostInputKind.VIEW_ONLY) return false
        val action = when (event.kind) {
            4 -> when (event.keyCode) {
                0x5b -> {
                    if (event.action == 1) {
                        winHeld = true; winUsedForCombo = false
                        return true
                    } else {
                        val fireHome = winHeld && !winUsedForCombo
                        winHeld = false; winUsedForCombo = false
                        if (!fireHome) return true
                        0x5b
                    }
                }
                0x09 -> {
                    if (event.action == 1 && (winHeld || (event.modifiers and 8) != 0)) {
                        winUsedForCombo = true
                        0x09
                    } else return true
                }
                0x1b -> {
                    if (event.action == 1) return true
                    0x1b
                }
                else -> return true
            }
            2 -> when (event.keyCode) {
                1 -> event.action
                2 -> if (event.action == 1) 2 else return true
                3 -> if (event.action == 1) 3 else return true
                else -> return true
            }
            else -> event.action
        }
        return input.enqueue(media, generation, event.kind, event.x, event.y, action, event.text)
    }
    override fun pauseAndJoin() { winHeld = false; winUsedForCombo = false; input.pauseAndJoin() }
    override fun release() { winHeld = false; winUsedForCombo = false; input.release() }
    override fun releaseAndJoin() { winHeld = false; winUsedForCombo = false; input.releaseAndJoin() }
}
