// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import android.view.Surface
import io.github.chenming0v0.oreach.domain.MediaAuthorization
import io.github.chenming0v0.oreach.domain.MediaRole
import io.github.chenming0v0.oreach.domain.MediaTarget
import io.github.chenming0v0.oreach.media.client.SessionAudioOutput
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 本地播放所有者绑定批准和实际启动回执，不依赖远端输入授权。 */
internal class ClientPlaybackVolume(
    private val current: () -> MediaUiState,
    private val authorized: (MediaTarget) -> Boolean,
) {
    private class Owner(val auth: MediaAuthorization, val surfaceId: Long, val audio: SessionAudioOutput) {
        var target: MediaTarget? = null
    }
    private val monitor = Any()
    private var owner: Owner? = null
    private val mutableChanges = MutableStateFlow(0L)
    val changes = mutableChanges.asStateFlow()
    // Java 音频回调只发信号；消费者重新读取当前所有者，旧通知不能回填旧状态。
    private fun changed() { mutableChanges.update { it + 1 } }

    fun register(auth: MediaAuthorization, surfaceId: Long, surface: Surface) = synchronized(monitor) {
        check(auth.role == MediaRole.Client && owner == null) { "busy: 本地音频所有者不可登记" }
        owner = Owner(auth, surfaceId, SessionAudioOutput.register(surface, ::changed))
        changed()
    }
    fun bind(auth: MediaAuthorization, target: MediaTarget) = synchronized(monitor) {
        val held = owner?.takeIf { it.auth == auth } ?: return@synchronized
        check(held.target == null) { "busy: 本地音频已经绑定媒体目标" }
        held.target = target
        changed()
    }
    /** 同 Surface 新 sink 只可接管仍存在的播放 owner；Stop 清空后禁止重新登记。 */
    fun reattach(auth: MediaAuthorization, surfaceId: Long, surface: Surface, target: MediaTarget) = synchronized(monitor) {
        val held = owner ?: error("cancelled: 本地音频所有者已停止")
        check(held.auth == auth && held.surfaceId == surfaceId && held.target == target) { "stale_generation: 音频重绑目标已变化" }
        held.audio.close()
        owner = Owner(auth, surfaceId, SessionAudioOutput.register(surface, ::changed)).also { it.target = target }
        changed()
    }
    fun clear(surfaceId: Long? = null) = synchronized(monitor) {
        val held = owner ?: return@synchronized
        if (surfaceId != null && held.surfaceId != surfaceId) return@synchronized
        owner = null
        held.audio.close()
        changed()
    }
    private fun matches(held: Owner, auth: MediaAuthorization, target: MediaTarget): Boolean {
        val state = current()
        return held.auth == auth && held.target == target && state.authorization == auth &&
            auth.role == MediaRole.Client && !state.host && state.phase == "streaming" && state.failure == null &&
            state.mediaId.toULong() == target.mediaId && state.generation.toULong() == target.generation &&
            authorized(target)
    }
    fun percent(auth: MediaAuthorization): Int? = synchronized(monitor) {
        val held = owner ?: return@synchronized null
        val target = held.target ?: return@synchronized null
        if (!matches(held, auth, target)) return@synchronized null
        held.audio.volumePercent().takeIf { it >= 0 }
    }
    fun setVolume(auth: MediaAuthorization, target: MediaTarget, percent: Int): Int = synchronized(monitor) {
        require(percent in 0..100) { "音量必须在 0..100 之间" }
        val held = owner ?: error("unsupported: 本会话没有本地播放音频")
        check(matches(held, auth, target)) { "stale_generation: 音频所属批准或媒体目标已变化" }
        val applied = held.audio.setVolume(percent)
        check(matches(held, auth, target) && held.audio.volumePercent() == applied) { "cancelled: 调整音量时会话已停止" }
        applied
    }
}
