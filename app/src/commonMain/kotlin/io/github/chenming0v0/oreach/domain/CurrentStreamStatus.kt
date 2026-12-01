// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

enum class CurrentStreamOutcome(val wire: String) {
    Idle("idle"), Pending("pending"), Applied("applied"), Unsupported("unsupported"),
    Rejected("rejected"), Failed("failed"), Stopped("stopped"),
}
enum class CurrentStreamPhase(val wire: String) {
    Stable("stable"), Validating("validating"), Preparing("preparing"), PeerPrepared("peer_prepared"),
    Draining("draining"), Committing("committing"), Starting("starting"), AwaitingReceipts("awaiting_receipts"),
    Finalizing("finalizing"), Stopping("stopping"), Closed("closed"),
}
data class CurrentStreamCapability(
    val controlVersion: UInt, val routeEpochVersion: UInt, val canChangeCurrent: Boolean, val reason: String?,
)
data class CurrentStreamError(val code: String, val stage: String, val detail: String, val retryable: Boolean)

/** 全部字段来自独立v2回复，nullable字段在JSON中也必须显式出现。 */
data class CurrentStreamStatus(
    val sessionId: String, val target: MediaTarget, val requestId: String?,
    val outcome: CurrentStreamOutcome, val phase: CurrentStreamPhase,
    val streamRevision: ULong, val appliedRevision: ULong?,
    val fromStreamRevision: ULong?, val toStreamRevision: ULong?, val requested: CurrentStreamOptions?,
    val capability: CurrentStreamCapability, val currentStreamUsable: Boolean,
    val cleanupPending: Boolean, val remainingMs: ULong?, val observed: CurrentStreamObservation,
    val missingEvidence: List<String>, val error: CurrentStreamError?,
) {
    fun matches(key: CurrentStreamKey): Boolean = sessionId == key.attempt.sessionId && target == key.target &&
        requestId == key.requestId && fromStreamRevision == key.fromStreamRevision &&
        (key.toStreamRevision == null || key.toStreamRevision == toStreamRevision)

    fun strictApplied(): Boolean = outcome == CurrentStreamOutcome.Applied && runCatching { requireValid() }.isSuccess

    private fun hasAppliedEvidence(): Boolean = outcome == CurrentStreamOutcome.Applied && phase == CurrentStreamPhase.Stable &&
        requestId != null && fromStreamRevision != null && toStreamRevision != null &&
        toStreamRevision > fromStreamRevision && streamRevision == toStreamRevision && appliedRevision == toStreamRevision &&
        currentStreamUsable && !cleanupPending && remainingMs == null && error == null && missingEvidence.isEmpty() &&
        requested?.let { observed.confirms(it) } == true

    internal fun requireValid() {
        require(sessionId.isNotBlank() && target.mediaId > 0uL && target.generation > 0uL && streamRevision > 0uL)
        require(requestId == null || currentStreamRequestId(requestId))
        require(fromStreamRevision == null || fromStreamRevision > 0uL)
        require(toStreamRevision == null || (fromStreamRevision != null && toStreamRevision > fromStreamRevision))
        require(missingEvidence.all { it.isNotBlank() } && missingEvidence.distinct().size == missingEvidence.size)
        require(capability.controlVersion > 0u && capability.routeEpochVersion > 0u)
        require(capability.reason == null || capability.reason.isNotBlank())
        if (capability.canChangeCurrent) {
            require(capability.controlVersion == 2u && capability.routeEpochVersion == 2u && capability.reason == null)
            require(phase == CurrentStreamPhase.Stable && currentStreamUsable && !cleanupPending)
        } else require(capability.reason != null)
        error?.let { require(it.code.isNotBlank() && it.stage.isNotBlank() && it.detail.isNotBlank()) }
        observed.requireValid(streamRevision)
        if (requestId == null) {
            require(fromStreamRevision == null && toStreamRevision == null && requested == null)
            require(outcome in setOf(CurrentStreamOutcome.Idle, CurrentStreamOutcome.Stopped))
        } else require(fromStreamRevision != null && requested != null && outcome != CurrentStreamOutcome.Idle)
        if (toStreamRevision != null) require(streamRevision == fromStreamRevision || streamRevision == toStreamRevision)
        else if (fromStreamRevision != null && !(outcome == CurrentStreamOutcome.Rejected && error?.code == "stale_revision")) {
            require(streamRevision == fromStreamRevision)
        }
        if (cleanupPending) require(phase == CurrentStreamPhase.Stopping && !currentStreamUsable)
        if (phase in setOf(CurrentStreamPhase.Draining, CurrentStreamPhase.Committing, CurrentStreamPhase.Starting,
                CurrentStreamPhase.AwaitingReceipts, CurrentStreamPhase.Finalizing, CurrentStreamPhase.Stopping, CurrentStreamPhase.Closed)) {
            require(!currentStreamUsable)
        }
        if (outcome != CurrentStreamOutcome.Applied) require(appliedRevision == null)
        when (outcome) {
            CurrentStreamOutcome.Idle -> require(phase == CurrentStreamPhase.Stable && error == null && remainingMs == null && !cleanupPending)
            CurrentStreamOutcome.Pending -> {
                require(phase !in setOf(CurrentStreamPhase.Stable, CurrentStreamPhase.Stopping, CurrentStreamPhase.Closed))
                require(remainingMs != null && error == null && !capability.canChangeCurrent && !cleanupPending)
                if (phase.ordinal >= CurrentStreamPhase.PeerPrepared.ordinal) require(toStreamRevision != null)
            }
            CurrentStreamOutcome.Applied -> require(hasAppliedEvidence()) { "Applied缺少本轮实际参数或新呈现帧证明" }
            CurrentStreamOutcome.Unsupported, CurrentStreamOutcome.Rejected, CurrentStreamOutcome.Failed -> {
                require(error != null && remainingMs == null)
            }
            CurrentStreamOutcome.Stopped -> require(!currentStreamUsable && remainingMs == null &&
                ((phase == CurrentStreamPhase.Stopping && cleanupPending) || (phase == CurrentStreamPhase.Closed && !cleanupPending)))
        }
    }

    fun result(): CurrentStreamChangeResult {
        requireValid()
        return when (outcome) {
            CurrentStreamOutcome.Idle -> CurrentStreamChangeResult.Idle(this)
            CurrentStreamOutcome.Pending -> CurrentStreamChangeResult.Pending(this)
            CurrentStreamOutcome.Applied -> CurrentStreamChangeResult.Applied(this)
            CurrentStreamOutcome.Unsupported -> CurrentStreamChangeResult.Unsupported(this, requireNotNull(error))
            CurrentStreamOutcome.Rejected -> CurrentStreamChangeResult.Rejected(this, requireNotNull(error))
            CurrentStreamOutcome.Failed -> CurrentStreamChangeResult.Failed(this, requireNotNull(error))
            CurrentStreamOutcome.Stopped -> CurrentStreamChangeResult.Stopped(this)
        }
    }

    companion object {
        fun parse(raw: String): CurrentStreamStatus = CurrentStreamStatusJson.parse(raw)
        fun parse(raw: String, expected: CurrentStreamSubmission): CurrentStreamStatus = parse(raw).also {
            require(it.matches(expected.key) && it.requested == expected.options) { "流状态与原请求的身份、代次或选项不一致" }
        }
    }
}

/** 与S0结果分离，保留旧StreamChangeResult穷举调用点的源码兼容。 */
sealed interface CurrentStreamChangeResult {
    val status: CurrentStreamStatus
    data class Idle(override val status: CurrentStreamStatus) : CurrentStreamChangeResult
    data class Pending(override val status: CurrentStreamStatus) : CurrentStreamChangeResult
    data class Applied(override val status: CurrentStreamStatus) : CurrentStreamChangeResult
    data class Unsupported(override val status: CurrentStreamStatus, val error: CurrentStreamError) : CurrentStreamChangeResult
    data class Rejected(override val status: CurrentStreamStatus, val error: CurrentStreamError) : CurrentStreamChangeResult
    data class Failed(override val status: CurrentStreamStatus, val error: CurrentStreamError) : CurrentStreamChangeResult
    data class Stopped(override val status: CurrentStreamStatus) : CurrentStreamChangeResult
}
