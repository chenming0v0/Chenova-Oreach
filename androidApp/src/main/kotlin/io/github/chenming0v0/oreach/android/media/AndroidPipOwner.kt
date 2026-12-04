// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import io.github.chenming0v0.oreach.domain.MediaAuthorization
import io.github.chenming0v0.oreach.domain.MediaTarget
import io.github.chenming0v0.oreach.domain.MediaUiState as SharedMediaState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class PipSession(val authorization: MediaAuthorization, val target: MediaTarget)
internal data class PipPresentation(
    val session: PipSession? = null,
    val active: Boolean = false,
    val entering: Boolean = false,
    val inputBlocked: Boolean = false,
    val revision: Long = 0,
    val failure: String? = null,
)

/** 所有窗口/视图操作在主线程执行；媒体等待由应用级 scope 承担。 */
internal class AndroidPipOwner(
    private val scope: CoroutineScope,
    private val surface: PipSurface,
    private val current: () -> PipSession?,
    private val authorized: suspend (PipSession) -> Boolean,
    private val inputGate: (PipSession, Boolean) -> Unit,
    private val flushInput: suspend (PipSession) -> Unit,
    private val closeSession: (PipSession) -> Unit,
) {
    private class Lease(val window: PipWindow, val session: PipSession) {
        var finishing = false
        var closed = false
        var retired = false
    }
    private var window: PipWindow? = null
    private var lease: Lease? = null
    private var shared: SharedMediaState? = null
    private var resumed = false
    private var focused = false
    private val mutable = MutableStateFlow(PipPresentation())
    val state = mutable.asStateFlow()

    fun attach(candidate: PipWindow) {
        if (window === candidate) return
        lease?.let { closeLease(it.window) }
        lease = null
        window = candidate
        resumed = false; focused = false
        publish(active = false, entering = false)
    }
    fun update(value: SharedMediaState) {
        shared = value
        refresh()
    }
    fun refresh() {
        val held = lease
        val actual = current()
        if (held != null && actual != held.session) {
            if (actual != null) {
                // 保留旧租约作为迟到 stop/destroy 的回收目标，直到窗口真正恢复。
                held.retired = true
                publish(active = false, entering = false)
                return
            }
            if (!held.closed && !held.retired && !held.finishing) { held.finishing = true; held.window.finish() }
        }
        publish()
    }
    fun resumed(candidate: PipWindow) {
        if (window !== candidate) return
        resumed = true
        if (!candidate.inPip && !state.value.active) {
            lease = null
            publish(active = false, entering = false)
        } else publish()
    }
    fun focusChanged(candidate: PipWindow, value: Boolean) {
        if (window !== candidate) return
        focused = value
        publish()
    }
    fun paused(candidate: PipWindow) {
        if (window !== candidate) return
        resumed = false
        publish()
    }
    fun retainsWindow(candidate: PipWindow): Boolean = window === candidate && lease != null

    /** 返回成功只代表系统接收请求；active 只能由 modeChanged 回填。 */
    fun action(value: SharedMediaState): (() -> Unit)? {
        val activity = window ?: return null
        val session = eligible(value) ?: return null
        if (!resumed || !focused || !activity.supported || !activity.usable || lease != null || activity.inPip ||
            remoteSize?.first != session || !surface.available(session, activity)) return null
        return { enter(activity, session) }
    }
    private fun eligible(value: SharedMediaState): PipSession? {
        if (!value.canPresent || value.stopBusy) return null
        val session = PipSession(value.authorization ?: return null, value.target ?: return null)
        return session.takeIf { current() == it }
    }
    private fun enter(activity: PipWindow, session: PipSession) {
        if (window !== activity || lease != null || !resumed || !focused || !activity.supported || !activity.usable ||
            shared?.let(::eligible) != session) return
        val held = Lease(activity, session)
        lease = held
        publish(entering = true, failure = null)
        scope.launch(Dispatchers.Main.immediate) {
            try {
                // inputGate 已同步关闸并释放本地按键；等待远端 release_all 后才调用系统。
                flushInput(session)
                check(withContext(Dispatchers.IO) { authorized(session) }) { "当前远控授权已失效" }
                if (lease !== held || window !== activity) return@launch
                check(resumed && focused && activity.usable && surface.available(session, activity) && shared?.let(::eligible) == session) { "当前窗口或媒体目标已变化" }
                val local = requireNotNull(shared)
                // 尺寸由平台更新到此 owner，不使用 UI 大小或编码请求配置。
                val size = requireNotNull(remoteSize?.takeIf { it.first == session }) { "当前远端尺寸不可用" }.second
                check(local.canPresent)
                if (!activity.enter(size.first, size.second)) reject(held, "系统未允许进入画中画")
            } catch (cancelled: CancellationException) {
                reject(held, "画中画请求已取消")
                throw cancelled
            } catch (failure: Exception) {
                reject(held, failure.message ?: "无法进入画中画")
            }
        }
    }
    private var remoteSize: Pair<PipSession, Pair<Int, Int>>? = null
    fun dimensions(session: PipSession?, width: Int?, height: Int?) {
        remoteSize = if (session != null && width != null && height != null && width in 1..32767 && height in 1..32767)
            session to (width to height) else null
    }
    private fun reject(held: Lease, reason: String) {
        if (lease !== held) return
        lease = null
        publish(active = false, entering = false, failure = reason)
    }
    fun modeChanged(candidate: PipWindow, active: Boolean) {
        val held = lease ?: return
        if (window !== candidate || held.window !== candidate) return
        if (current() != held.session) { refresh(); return }
        // 恢复先收到 false、后收到 onResume；关闭先收到 false、后收到 onStop。
        // 保留 lease 到相应生命周期事件，不能在 false 时误判为恢复。
        if (!active && resumed) lease = null
        publish(active = active, entering = false)
    }
    fun stopped(candidate: PipWindow) {
        if (window !== candidate) return
        resumed = false; focused = false
        closeLease(candidate)
        publish(active = false, entering = false)
    }
    fun destroyed(candidate: PipWindow) {
        if (window !== candidate) return
        if (lease != null) closeLease(candidate) else current()?.let(closeSession)
        resumed = false; focused = false; window = null
        surface.releaseInput()
        shared = null; remoteSize = null
        publish(active = false, entering = false)
    }
    private fun closeLease(candidate: PipWindow) {
        val held = lease?.takeIf { it.window === candidate } ?: return
        if (held.closed) return
        // stop 后仍可能收到 destroy；不能再次取 current() 误回收后来接管的会话。
        held.closed = true
        closeSession(held.session)
    }
    private fun publish(
        active: Boolean = mutable.value.active,
        entering: Boolean = mutable.value.entering,
        failure: String? = mutable.value.failure,
    ) {
        val session = current()
        val blocked = window != null && (!resumed || !focused || lease != null || active || entering)
        val before = mutable.value
        val next = PipPresentation(lease?.session ?: session, active, entering, blocked, before.revision, failure)
        if (next != before) mutable.value = next.copy(revision = before.revision + 1)
        if (blocked) surface.releaseInput()
        if (session != null) inputGate(session, blocked)
    }
}
