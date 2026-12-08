// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host.input

import io.github.chenming0v0.oreach.android.media.host.CaptureGeometry
import org.json.JSONObject

internal data class HostInputEvent(
    val kind: Int, val x: Double, val y: Double, val action: Int,
    val pointerId: Long = 0, val keyCode: Int = 0, val modifiers: Int = 0,
    val flags: Int = 0, val pressure: Double = 1.0, val text: ByteArray = byteArrayOf(),
) {
    val move get() = kind == 1 || (kind == 6 && action == 3)
}

internal enum class HostInputKind(val label: String) {
    ROOT("Root"), SHIZUKU("Shizuku"), ACCESSIBILITY("无障碍"), VIEW_ONLY("仅观看");

    fun capabilities(available: Boolean) = JSONObject().apply {
        val enabled = available && this@HostInputKind != VIEW_ONLY
        for (key in listOf("relative_mouse", "absolute_mouse", "mouse_buttons", "scroll", "tap", "drag", "global_back", "global_home")) put(key, enabled)
        put("touch", enabled && this@HostInputKind in listOf(ROOT, SHIZUKU))
        put("raw_keyboard", enabled && this@HostInputKind in listOf(ROOT, SHIZUKU))
        put("text", enabled && this@HostInputKind == ACCESSIBILITY)
        put("requires_accessibility", this@HostInputKind == ACCESSIBILITY)
    }
}

internal interface HostInputBackend {
    val kind: HostInputKind
    fun activate(media: Long, generation: Long, geometry: CaptureGeometry, enabled: Boolean): Boolean
    fun updateGeometry(media: Long, generation: Long, geometry: CaptureGeometry, enabled: Boolean): Boolean
    fun enqueue(media: Long, generation: Long, event: HostInputEvent): Boolean
    fun awaitReady() = Unit
    fun pauseAndJoin()
    fun release()
    fun releaseAndJoin()
}
