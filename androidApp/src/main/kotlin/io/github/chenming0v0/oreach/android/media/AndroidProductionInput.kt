// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import io.github.chenming0v0.oreach.domain.CurrentStreamKey
import io.github.chenming0v0.oreach.domain.InputPauseToken
import io.github.chenming0v0.oreach.domain.MediaInputBarrier
import io.github.chenming0v0.oreach.domain.MediaTarget
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 流代次只取公共 barrier；此处串行原生调用，并让禁用前的本地排队项失效。 */
internal class AndroidProductionInput(
    private val barrier: () -> MediaInputBarrier?,
    private val current: () -> MediaTarget?,
    private val active: () -> Boolean,
    private val changing: () -> CurrentStreamKey?,
) {
    private class Permission(val requested: Boolean, val blocked: Boolean = false) {
        val enabled: Boolean get() = requested && !blocked
    }
    data class Ticket internal constructor(val target: MediaTarget, val token: InputPauseToken?,
        internal val permission: Any, internal val releaseOnly: Boolean)
    private val permission = MutableStateFlow(Permission(true))
    val enabled: Boolean get() = permission.value.enabled
    private val transportGate = Mutex()
    private var releasedChange: CurrentStreamKey? = null

    fun reset() { permission.value = Permission(true) }
    fun setEnabled(value: Boolean) {
        permission.update { if (it.requested == value) it else Permission(value, it.blocked) }
    }
    // 窗口同步禁用独立于异步许可恢复；迟到的启用不能抵消 PiP 阻断。
    fun setBlocked(value: Boolean) {
        permission.update { if (it.blocked == value) it else Permission(it.requested, value) }
    }

    fun capture(target: MediaTarget, releaseOnly: Boolean): Ticket? {
        val held = permission.value
        if (!active() || current() != target || (!held.enabled && !releaseOnly)) return null
        val gate = barrier()
        val token = gate?.capture(target)
        if (gate != null && token == null) return null
        return Ticket(target, token, held, releaseOnly)
    }

    suspend fun send(ticket: Ticket, action: suspend () -> Unit): Boolean {
        var sent = false
        val send: suspend () -> Unit = {
            serialized {
                if (active() && current() == ticket.target && permission.value === ticket.permission &&
                    (enabled || ticket.releaseOnly)) {
                    action()
                    sent = true
                }
            }
        }
        val gate = barrier()
        // 固定先取公共 barrier，再取传输锁；内部释放不能反向等待同一 barrier。
        if (gate == null) send() else ticket.token?.let { gate.send(it, send) }
        return sent
    }

    suspend fun release(target: MediaTarget, action: suspend () -> Unit) {
        var handled = false
        val release: suspend () -> Unit = {
            serialized {
                // 同一未完成交易已经真实释放过全部输入；旧 sink 已回收时不再向它补发。
                val change = changing()
                if (current() == target && (change == null || change != releasedChange)) action()
                handled = true
            }
        }
        val gate = barrier()
        val token = gate?.capture(target)
        if (token != null) gate.send(token, release)
        // pause 已等待在途普通输入；退休后也允许释放原目标，绝不借此发送普通事件。
        if (!handled) release()
    }

    /** 仅在 controller 的纯 ReleaseAll 得到完整接收回执后记录原交易身份。 */
    suspend fun <T> releaseForChange(key: CurrentStreamKey, action: suspend () -> T): T = serialized {
        action().also { releasedChange = key }
    }

    /** controller 的内部 ReleaseAll、Stop 与平台输入共用此锁，不再次进入 barrier。 */
    suspend fun <T> serialized(action: suspend () -> T): T = transportGate.withLock { action() }
}
