// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 输入的排队身份在UI线程捕获；暂停等候已进入传输层的请求真正返回。 */
internal class CurrentStreamInputBarrier(private val owner: StreamConfigurationOwner) : MediaInputBarrier {
    private data class State(val attempt: StreamAttemptKey? = null, val target: MediaTarget? = null,
        val epoch: Long = 0, val paused: Boolean = true)
    private val state = MutableStateFlow(State())
    private val gate = Mutex()

    private fun current(): State {
        while (true) {
            val before = state.value
            val stream = owner.streamConfiguration.value
            // 输入身份属于本次已提交启动；可选v2状态晚到不能换代或阻断旧引擎播放。
            val active = stream.attempt.takeIf { !stream.currentStreamRetired && it?.target != null && stream.phase in setOf(
                StreamConfigurationPhase.Submitted, StreamConfigurationPhase.StreamingUnconfirmed, StreamConfigurationPhase.Confirmed) }
            if (before.attempt == active && before.target == active?.target) return before
            val next = State(active, active?.target, before.epoch + 1, active == null)
            if (state.compareAndSet(before, next)) return next
        }
    }

    override fun capture(target: MediaTarget): InputPauseToken? = current().let {
        if (it.target == target && !it.paused) InputPauseToken(target, it.epoch) else null
    }

    override suspend fun send(token: InputPauseToken, action: suspend () -> Unit): Boolean = gate.withLock {
        if (capture(token.target) != token) return@withLock false
        action()
        true
    }

    override suspend fun pause(target: MediaTarget): InputPauseToken = gate.withLock {
        while (true) {
            val before = current()
            check(before.target == target && !before.paused) { "当前流已停止或输入已暂停" }
            val next = before.copy(epoch = before.epoch + 1, paused = true)
            if (state.compareAndSet(before, next)) return@withLock InputPauseToken(target, next.epoch)
        }
        @Suppress("UNREACHABLE_CODE")
        error("无法暂停已停止的流")
    }

    override fun resume(token: InputPauseToken) {
        val before = current()
        if (before.target == token.target && before.epoch == token.inputEpoch && before.paused) {
            state.compareAndSet(before, before.copy(paused = false))
        }
    }
}
