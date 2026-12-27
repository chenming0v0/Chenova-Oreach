// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

/** 无I/O的状态归约；由原owner在同一StateFlow上CAS提交。 */
internal object CurrentStreamState {
    fun attach(state: StreamConfigurationState, key: StreamAttemptKey, target: MediaTarget, revision: ULong): StreamConfigurationState? {
        if (!live(state) || !matches(state.attempt, key) || state.attempt?.target != target || revision == 0uL ||
            target.mediaId == 0uL || target.generation != key.authorizationGeneration) return null
        val existing = state.currentStream
        if (existing != null) return state.takeIf { existing.target == target && existing.streamRevision == revision }
        return state.copy(currentStream = CurrentStreamAttachment(requireNotNull(state.attempt), target, revision))
    }

    fun bindOptions(state: StreamConfigurationState, key: StreamAttemptKey, options: CurrentStreamOptions, liveBitrate: Boolean): StreamConfigurationState? {
        val attached = state.currentStream ?: return null
        if (!live(state) || !matches(state.attempt, key) || state.currentChange != null) return null
        if (attached.options != null) return state.takeIf { (state.startOptions ?: attached.options) == options }
        val submitted = state.submittedPreference ?: return null
        if (!options.matches(submitted)) return null
        val active = state.waitingBitrate ?: submitted
        return state.copy(currentStream = attached.copy(options = options.copy(bitrateKbps = active.bitrateKbps.toUInt()),
            qualityPreset = active.qualityPreset, liveBitrate = liveBitrate))
    }

    fun begin(state: StreamConfigurationState, target: MediaTarget, value: StreamPreference?, requestId: String, displayId: String?):
        Pair<StreamConfigurationState, CurrentStreamSubmission>? {
        val attached = state.currentStream ?: return null
        if (!live(state) || attached.target != target || !currentStreamRequestId(requestId)) return null
        val currentOptions = attached.options ?: return null
        val options = if (value == null) currentOptions else currentOptions.changed(value) ?: return null
        if (displayId != null && attached.displays?.canSelect(displayId) != true) return null
        // 同ID先按完整内容查重；已完成请求不会因新的stream revision而重新分配。
        attached.requests[requestId]?.let { return if (it.options == options && it.displayId == displayId) state to it else null }
        if (state.currentChange?.pending == true || attached.requests.size >= 256 || attached.highestAllocatedRevision == ULong.MAX_VALUE) return null
        val key = CurrentStreamKey(attached.attempt, target, requestId, attached.streamRevision, null)
        val submission = CurrentStreamSubmission(key, options, displayId)
        return state.copy(currentStream = attached.copy(requests = attached.requests + (requestId to submission)),
            currentChange = CurrentStreamChange(submission, qualityPreset = if (value == null) attached.qualityPreset else value.qualityPreset)) to submission
    }

    fun observe(state: StreamConfigurationState, key: CurrentStreamKey, status: CurrentStreamStatus): StreamConfigurationState? {
        val attached = state.currentStream ?: return null
        val change = state.currentChange ?: return null
        if (change.localFailure != null || !live(state) || !matches(state.attempt, key.attempt) || key.target != attached.target) return null
        if (runCatching { status.requireValid() }.isFailure) return null
        if (!status.matches(key) || !status.matches(change.key) || status.requested != change.submission.options) return null
        val previous = change.status
        if (previous == status) return state
        if (previous != null && previous.outcome != CurrentStreamOutcome.Pending) return null
        if (previous != null && status.outcome == CurrentStreamOutcome.Pending && status.phase.ordinal < previous.phase.ordinal) return null
        val to = status.toStreamRevision
        if (previous?.toStreamRevision == null && to != null && to <= attached.highestAllocatedRevision) return null
        val applied = status.outcome == CurrentStreamOutcome.Applied
        if (applied && !status.observed.follows(attached.lastAppliedObservation)) return null
        val retired = status.outcome == CurrentStreamOutcome.Stopped || status.phase == CurrentStreamPhase.Stopping ||
            status.phase == CurrentStreamPhase.Closed || (!status.currentStreamUsable && status.outcome != CurrentStreamOutcome.Pending)
        return state.copy(currentStream = attached.copy(
            streamRevision = if (applied) requireNotNull(to) else attached.streamRevision,
            options = if (applied) status.requested else attached.options,
            qualityPreset = if (applied) change.qualityPreset else attached.qualityPreset,
            lastAppliedObservation = if (applied) status.observed else attached.lastAppliedObservation,
            highestAllocatedRevision = maxOf(attached.highestAllocatedRevision, to ?: attached.highestAllocatedRevision)),
            currentChange = change.copy(status = status), currentStreamRetired = retired)
    }

    fun retire(state: StreamConfigurationState, key: StreamAttemptKey): StreamConfigurationState? =
        state.takeIf { matches(it.attempt, key) }?.copy(currentStreamRetired = true)

    private fun live(state: StreamConfigurationState): Boolean = !state.currentStreamRetired && state.phase in setOf(
        StreamConfigurationPhase.StreamingUnconfirmed, StreamConfigurationPhase.Confirmed)

    private fun matches(active: StreamAttemptKey?, key: StreamAttemptKey): Boolean = active != null &&
        active.sessionId == key.sessionId && active.authorizationGeneration == key.authorizationGeneration &&
        active.attemptRevision == key.attemptRevision && (key.target == null || active.target == key.target)
}
