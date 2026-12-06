// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import io.github.chenming0v0.oreach.domain.*
import kotlinx.coroutines.CancellationException

/** 只适配平台生命周期；交易、轮询和输入闸门由同一个公共controller拥有。 */
internal class AndroidCurrentStreamConfiguration(
    private val owner: StreamConfigurationOwner,
    private val transport: CurrentStreamTransport,
    enabled: Boolean = false,
    onDisplayChanged: suspend (MediaTarget, SessionDisplay) -> Unit = { _, _ -> },
) {
    val controller = CurrentStreamConfigurationController(owner, transport, enabled = enabled, onDisplayChanged = onDisplayChanged)
    private data class Initial(val attempt: StreamAttemptKey, val options: CurrentStreamOptions)
    @Volatile private var initial: Initial? = null
    @Volatile private var queried: StreamAttemptKey? = null

    fun submitted(attempt: StreamStartAttempt, payload: String) {
        initial = Initial(attempt.key, CurrentStreamOptions.parse(payload))
        queried = null
    }
    suspend fun streaming(attempt: StreamStartAttempt, target: MediaTarget) {
        val saved = initial?.takeIf { it.attempt == attempt.key } ?: return
        if (queried == attempt.key || owner.streamConfiguration.value.currentStream != null) return
        queried = attempt.key
        val status = try {
            CurrentStreamStatus.parse(transport.request(CurrentStreamRequests.statusOperation,
                CurrentStreamRequests.status(attempt.key, target)))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 旧engine尚无v2入口，继续原v1播放。
            return
        }
        if (status.sessionId != attempt.key.sessionId || status.target != target ||
            status.phase != CurrentStreamPhase.Stable || !status.currentStreamUsable || initial !== saved) return
        val liveBitrate = controller.supportsLiveBitrate(attempt.key, target)
        if (owner.attachCurrent(attempt.key, target, status.streamRevision)) {
            owner.bindCurrentOptions(attempt.key, saved.options, liveBitrate)
            controller.loadDisplays(target)
        }
    }
    fun retainsPresentation(target: MediaTarget): Boolean {
        val state = owner.streamConfiguration.value
        val change = state.currentChange ?: return false
        return !state.currentStreamRetired && change.key.target == target && change.pending
    }
    fun retire(attempt: StreamStartAttempt?) {
        attempt?.let { owner.retireCurrent(it.key) }
        if (initial?.attempt == attempt?.key) initial = null
    }
}
