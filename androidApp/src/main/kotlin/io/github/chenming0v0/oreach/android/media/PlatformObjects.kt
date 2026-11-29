// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import android.view.Surface
import io.github.chenming0v0.oreach.android.NativeEnginePort
import io.github.chenming0v0.oreach.android.media.host.HostCaptureBridge

/** JNI 只转发到同一 oreach_engine 的 registry，不保存地址、不创建第二份登记表。 */
object RegistryNative {
    external fun register(token: Long, value: Any, capture: Boolean): Long
    external fun unregister(token: Long, id: Long, capture: Boolean): Boolean
}

class PlatformObjects(private val native: NativeEnginePort) {
    private data class Entry(val lease: NativeEnginePort.Lease, val capture: Boolean)
    private val entries = mutableMapOf<Long, Entry>()
    fun surface(value: Surface): Long = add(value, false)
    fun capture(value: HostCaptureBridge): Long = add(value, true)
    @Synchronized private fun add(value: Any, capture: Boolean): Long {
        val lease = native.retain()
        try {
            val id = RegistryNative.register(lease.engine.platformToken().toLong(), value, capture)
            check(id != 0L)
            entries[id] = Entry(lease, capture)
            return id
        } catch (failure: Throwable) { lease.close(); throw failure }
    }
    /** busy 返回 false 且保留 Engine；所有消费者 join 后重试。 */
    @Synchronized fun remove(id: Long): Boolean {
        val entry = entries[id] ?: return true
        if (!RegistryNative.unregister(entry.lease.engine.platformToken().toLong(), id, entry.capture)) return false
        entries.remove(id)
        entry.lease.close()
        return true
    }
    @Synchronized fun contains(id: Long) = entries.containsKey(id)
}
