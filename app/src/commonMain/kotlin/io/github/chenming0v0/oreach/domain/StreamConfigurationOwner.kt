// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 平台在第一次挂起前 begin；回调携带原 attempt，停止后不能重新写活。 */
class StreamConfigurationOwner : StreamConfigurationPort {
    private val mutable = MutableStateFlow(StreamConfigurationState(capability = waitingCapability()))
    override val streamConfiguration = mutable.asStateFlow()

    override suspend fun saveNextStart(value: StreamPreference): StreamChangeResult {
        StreamConfigurationPolicy.validate(value)?.let { return StreamChangeResult.Unsupported(it) }
        while (true) {
            val current = mutable.value
            if (value.revision != current.nextPreference.revision) return StreamChangeResult.Failed("配置已更新，请重新选择")
            val next = value.copy(revision = current.nextPreference.revision + 1)
            if (mutable.compareAndSet(current, current.copy(nextPreference = next)))
                return StreamChangeResult.SavedForNextStart(next.revision)
        }
    }

    override suspend fun changeCurrent(target: MediaTarget, value: StreamPreference): StreamChangeResult =
        StreamChangeResult.Unsupported(if (mutable.value.attempt?.target != target) "当前媒体目标已失效"
            else "当前会话不支持修改流配置，可保存用于下次连接")

    fun begin(authorization: MediaAuthorization): StreamStartAttempt {
        require(authorization.role == MediaRole.Client) { "流配置仅用于播放端启动" }
        while (true) {
            val current = mutable.value
            check(current.phase in listOf(StreamConfigurationPhase.Idle, StreamConfigurationPhase.Closed)) { "上一条媒体流尚未回收" }
            val key = StreamAttemptKey(authorization.sessionId, authorization.generation,
                (current.attempt?.attemptRevision ?: 0) + 1)
            val next = current.copy(submittedPreference = current.nextPreference, attempt = key,
                phase = StreamConfigurationPhase.Starting, capability = waitingCapability(), confirmed = null, error = null,
                currentStream = null, currentChange = null, currentStreamRetired = false)
            if (mutable.compareAndSet(current, next)) return StreamStartAttempt(key, requireNotNull(next.submittedPreference))
        }
    }

    /** 精确交集在真实 offer 与本机能力到齐之后设置；调用者随后验证冻结偏好。 */
    fun capabilities(key: StreamAttemptKey, value: StreamConfigurationCapability): Boolean = update(key) { current ->
        if (current.phase != StreamConfigurationPhase.Starting) null else current.copy(capability = value.copy(canChangeCurrent = false))
    }

    fun submitted(key: StreamAttemptKey, target: MediaTarget): Boolean = update(key) { current ->
        if (current.phase != StreamConfigurationPhase.Starting || target.generation != key.authorizationGeneration) null
        else current.copy(attempt = current.attempt?.copy(target = target), phase = StreamConfigurationPhase.Submitted)
    }

    fun streaming(key: StreamAttemptKey, target: MediaTarget): Boolean = update(key) { current ->
        if (current.currentStreamRetired || current.currentChange != null || current.attempt?.target != target || current.phase !in listOf(
                StreamConfigurationPhase.Submitted, StreamConfigurationPhase.StreamingUnconfirmed)) null
        else current.copy(phase = StreamConfigurationPhase.StreamingUnconfirmed)
    }

    fun failed(key: StreamAttemptKey, reason: String): Boolean = update(key) { current ->
        if (current.phase in listOf(StreamConfigurationPhase.Idle, StreamConfigurationPhase.Closed)) null
        else current.copy(phase = StreamConfigurationPhase.Failed, error = reason, confirmed = null, currentStreamRetired = true)
    }

    /** 仅在平台完成释放后调用；保留提交值供诊断，下一次 begin 推进独立代次。 */
    fun closed(key: StreamAttemptKey): Boolean = update(key) { current ->
        current.copy(phase = StreamConfigurationPhase.Closed, confirmed = null, currentStreamRetired = true)
    }

    fun attachCurrent(key: StreamAttemptKey, target: MediaTarget, streamRevision: ULong): Boolean = update(key) {
        CurrentStreamState.attach(it, key, target, streamRevision)
    }

    /** 平台提交初次启动时使用的完整options；只绑定一次，不从next偏好回读。 */
    fun bindCurrentOptions(key: StreamAttemptKey, options: CurrentStreamOptions): Boolean = update(key) {
        CurrentStreamState.bindOptions(it, key, options)
    }

    fun beginChange(target: MediaTarget, value: StreamPreference?, requestId: String,
        expected: CurrentStreamAttachment? = null, displayId: String? = null): CurrentStreamSubmission? {
        while (true) {
            val current = mutable.value
            if (expected != null && current.currentStream != expected) return null
            val (next, submission) = CurrentStreamState.begin(current, target, value, requestId, displayId) ?: return null
            if (mutable.compareAndSet(current, next)) return submission
        }
    }

    fun publishDisplays(key: StreamAttemptKey, target: MediaTarget, displays: SessionDisplays): Boolean = update(key) { state ->
        val stream = state.currentStream ?: return@update null
        if (state.currentStreamRetired || stream.target != target) null else state.copy(currentStream = stream.copy(displays = displays))
    }

    fun observeChange(key: CurrentStreamKey, status: CurrentStreamStatus): Boolean = update(key.attempt) {
        CurrentStreamState.observe(it, key, status)
    }

    /** 本地传输失败单独记录；不会制造引擎的Applied/Stopped回执。 */
    fun failCurrentChange(key: CurrentStreamKey, reason: String, retired: Boolean): Boolean = update(key.attempt) { state ->
        val change = state.currentChange
        if (change == null || change.submission.key != key || !change.pending) null
        else state.copy(currentChange = change.copy(localFailure = reason),
            currentStreamRetired = state.currentStreamRetired || retired)
    }

    fun currentStopFailed(key: CurrentStreamKey): Boolean = update(key.attempt) { state ->
        val change = state.currentChange
        if (change == null || !state.currentStreamRetired || change.submission.key != key) null
        else state.copy(currentChange = change.copy(localFailure = "停止请求尚未确认，请重试停止以完成资源回收"))
    }

    fun retireCurrent(key: StreamAttemptKey) {
        update(key) { CurrentStreamState.retire(it, key) }
    }

    private fun update(key: StreamAttemptKey, transform: (StreamConfigurationState) -> StreamConfigurationState?): Boolean {
        while (true) {
            val current = mutable.value
            val active = current.attempt ?: return false
            if (current.phase == StreamConfigurationPhase.Closed || active.sessionId != key.sessionId ||
                active.authorizationGeneration != key.authorizationGeneration || active.attemptRevision != key.attemptRevision ||
                (key.target != null && key.target != active.target)) return false
            val next = transform(current) ?: return false
            if (mutable.compareAndSet(current, next)) return true
        }
    }

    private companion object {
        fun waitingCapability() = StreamConfigurationCapability(canConfigureNextStart = true,
            reason = "连接时核验对端与本机能力；当前帧率尚未确认")
    }
}
