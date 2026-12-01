// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

/** 流代次独立于偏好、初次启动尝试和授权代次。 */
data class CurrentStreamKey(
    val attempt: StreamAttemptKey, val target: MediaTarget,
    val requestId: String, val fromStreamRevision: ULong, val toStreamRevision: ULong?,
) {
    init {
        requireCurrentTarget(attempt, target)
        require(currentStreamRequestId(requestId)) { "流切换请求编号须为32位小写十六进制" }
        require(fromStreamRevision > 0uL && (toStreamRevision == null || toStreamRevision > fromStreamRevision))
    }
}

data class CurrentStreamSubmission(val key: CurrentStreamKey, val options: CurrentStreamOptions)

interface CurrentStreamTransport {
    suspend fun request(operation: String, payload: String): String
}

data class InputPauseToken(val target: MediaTarget, val inputEpoch: Long)

interface MediaInputBarrier {
    fun capture(target: MediaTarget): InputPauseToken?
    suspend fun send(token: InputPauseToken, action: suspend () -> Unit): Boolean
    suspend fun pause(target: MediaTarget): InputPauseToken
    fun resume(token: InputPauseToken)
}

/** C0只固定接缝；I1完成所有生产输入路径与交易接线之后才允许开放。 */
class CurrentStreamConfigurationController(
    private val owner: StreamConfigurationOwner,
    private val transport: CurrentStreamTransport,
) : StreamConfigurationPort {
    override val streamConfiguration = owner.streamConfiguration
    override val inputBarrier: MediaInputBarrier? get() = null

    override suspend fun saveNextStart(value: StreamPreference): StreamChangeResult = owner.saveNextStart(value)

    override suspend fun changeCurrent(target: MediaTarget, value: StreamPreference): StreamChangeResult =
        StreamChangeResult.Unsupported("当前流切换尚未完成输入闸门与交易接线，可保存用于下次连接")
}

/** 初次启动的完整options必须由真实启动payload绑定，尤其不能猜测音频策略。 */
data class CurrentStreamAttachment(
    val attempt: StreamAttemptKey, val target: MediaTarget, val streamRevision: ULong,
    val options: CurrentStreamOptions? = null,
    internal val highestAllocatedRevision: ULong = streamRevision,
    internal val lastAppliedObservation: CurrentStreamObservation? = null,
    internal val requests: Map<String, CurrentStreamSubmission> = emptyMap(),
)

data class CurrentStreamChange(val submission: CurrentStreamSubmission, val status: CurrentStreamStatus? = null) {
    val key: CurrentStreamKey get() = submission.key.copy(toStreamRevision = status?.toStreamRevision ?: submission.key.toStreamRevision)
    val pending: Boolean get() = status == null || status.outcome == CurrentStreamOutcome.Pending
    val result: CurrentStreamChangeResult? get() = status?.result()
}

internal fun currentStreamRequestId(value: String): Boolean =
    value.length == 32 && value.all { it in '0'..'9' || it in 'a'..'f' }

internal fun requireCurrentTarget(attempt: StreamAttemptKey, target: MediaTarget) {
    require(attempt.sessionId.isNotBlank() && attempt.attemptRevision > 0 && target.mediaId > 0uL)
    require(target.generation > 0uL && target.generation == attempt.authorizationGeneration)
    require(attempt.target == null || attempt.target == target)
}
