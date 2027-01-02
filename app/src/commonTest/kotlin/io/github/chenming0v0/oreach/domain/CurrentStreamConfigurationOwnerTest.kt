// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.coroutines.test.runTest
import kotlin.test.*

class CurrentStreamConfigurationOwnerTest {
    @Test fun attachmentRequiresStreamingAndExactAttemptTargetGeneration() {
        val f = Fixture(attach = false)
        assertFalse(f.owner.attachCurrent(f.start.key.copy(sessionId = "other"), f.target, 1uL))
        assertFalse(f.owner.attachCurrent(f.start.key.copy(attemptRevision = 99), f.target, 1uL))
        assertFalse(f.owner.attachCurrent(f.start.key, f.target.copy(mediaId = 99uL), 1uL))
        assertFalse(f.owner.attachCurrent(f.start.key, f.target.copy(generation = 2uL), 1uL))
        assertFalse(f.owner.attachCurrent(f.start.key, f.target, 0uL))
        assertTrue(f.owner.attachCurrent(f.start.key, f.target, 1uL))
        assertTrue(f.owner.attachCurrent(f.start.key, f.target, 1uL))
        assertFalse(f.owner.attachCurrent(f.start.key, f.target, 2uL))
        val owner = StreamConfigurationOwner()
        val start = owner.begin(f.authorization)
        assertTrue(owner.submitted(start.key, f.target))
        assertFalse(owner.attachCurrent(start.key, f.target, 1uL))
    }

    @Test fun changeRequiresRealBoundOptionsAndRetainsMutedAudioAndPacketSize() {
        val f = Fixture(bind = false)
        assertNull(f.owner.beginChange(f.target, selected, requestId))
        val original = f.initial.copy(audio = "muted", packetSize = 768)
        assertFalse(f.owner.bindCurrentOptions(f.start.key, original.copy(bitrateKbps = 14000u)))
        assertTrue(f.owner.bindCurrentOptions(f.start.key, original))
        assertTrue(f.owner.bindCurrentOptions(f.start.key, original))
        assertFalse(f.owner.bindCurrentOptions(f.start.key, original.copy(audio = "stereo")))
        val maximum = selected.copy(bitrateKbps = 500000, qualityPreset = null)
        val submission = requireNotNull(f.owner.beginChange(f.target, maximum, requestId))
        assertEquals("muted", submission.options.audio)
        assertEquals(768, submission.options.packetSize)
        assertEquals(500000u, submission.options.bitrateKbps)
        assertFalse(f.owner.bindCurrentOptions(f.start.key, original))
    }

    @Test fun savingNextKeepsInitialFrozenPreferenceAndCurrentSubmission() = runTest {
        val f = Fixture()
        val submission = f.begin()
        val before = f.state
        assertIs<StreamChangeResult.SavedForNextStart>(f.owner.saveNextStart(before.nextPreference.copy(fps = 60)))
        assertEquals(before.currentChange, f.state.currentChange)
        assertEquals(before.currentStream, f.state.currentStream)
        assertEquals(8000, f.state.submittedPreference?.bitrateKbps)
        assertEquals(30, f.start.preference.fps)
        assertEquals(60, f.state.nextPreference.fps)
        assertEquals(14000u, submission.options.bitrateKbps)
        assertNull(f.state.confirmed)
    }

    @Test fun repeatedRequestReusesOriginalSubmissionAndRejectsConflictingOrBusyChanges() {
        val f = Fixture()
        val submission = f.begin()
        val before = f.state
        assertEquals(submission, f.owner.beginChange(f.target, selected.copy(revision = 123), requestId))
        assertEquals(before, f.state)
        assertNull(f.owner.beginChange(f.target, selected.copy(bitrateKbps = 8000), requestId))
        assertNull(f.owner.beginChange(f.target, selected, otherId))
        assertNull(f.owner.beginChange(f.target.copy(mediaId = 999uL), selected, requestId))
        assertEquals(before, f.state)
    }

    @Test fun invalidSelectionOrCodecSwitchCannotCreateATransaction() {
        val f = Fixture()
        assertNull(f.owner.beginChange(f.target, selected.copy(fps = 59), requestId))
        assertNull(f.owner.beginChange(f.target, selected.copy(bitrateKbps = 500001, qualityPreset = null), requestId))
        assertNull(f.owner.beginChange(f.target, selected, "A".repeat(32)))
        assertNull(f.state.currentChange)
        val hevc = Fixture(bind = false)
        assertTrue(hevc.owner.bindCurrentOptions(hevc.start.key, hevc.initial.copy(codec = "hevc")))
        assertNull(hevc.owner.beginChange(hevc.target, selected.copy(codec = "av1"), requestId))
        assertNull(hevc.state.currentChange)
        val sameCodec = assertNotNull(hevc.owner.beginChange(hevc.target, selected, requestId))
        assertEquals("hevc", sameCodec.options.codec)
    }

    @Test fun pendingDoesNotAdvanceCurrentRevisionOrConfirmInitialAttempt() {
        val f = Fixture()
        val submission = f.begin()
        assertTrue(f.owner.observeChange(submission.key, f.pending))
        assertEquals(1uL, f.state.currentStream?.streamRevision)
        assertEquals(2uL, f.state.currentChange?.key?.toStreamRevision)
        assertIs<CurrentStreamChangeResult.Pending>(f.state.currentChange?.result)
        assertNull(f.state.confirmed)
        assertEquals(8000, f.state.submittedPreference?.bitrateKbps)
    }

    @Test fun oldInitialStreamingCallbacksCannotOverwriteCurrentChangeOrConfirmed() {
        val f = Fixture()
        val submission = f.begin()
        assertTrue(f.owner.observeChange(submission.key, f.pending))
        val pending = f.state
        assertFalse(f.owner.streaming(f.start.key, f.target))
        assertEquals(pending, f.state)
        assertTrue(f.owner.observeChange(submission.key, f.applied))
        val applied = f.state
        assertFalse(f.owner.streaming(f.start.key, f.target))
        assertEquals(applied, f.state)
        // S0的Confirmed也不接受初次streaming回退；currentChange不复用confirmed字段。
        assertEquals(StreamConfigurationPhase.StreamingUnconfirmed, applied.phase)
        assertNull(applied.confirmed)
    }

    @Test fun oldRevisionForeignSessionTargetRequestAttemptAndChangedOptionsAreRejected() {
        val f = Fixture()
        val submission = f.begin()
        val before = f.state
        val statuses = listOf(
            f.pending.copy(sessionId = "foreign"), f.pending.copy(target = f.target.copy(mediaId = 99uL)),
            f.pending.copy(target = f.target.copy(generation = 2uL)), f.pending.copy(requestId = otherId),
            f.pending.copy(fromStreamRevision = 2uL, toStreamRevision = 3uL, streamRevision = 3uL),
            f.pending.copy(requested = requireNotNull(f.pending.requested).copy(bitrateKbps = 8000u)),
        )
        for (status in statuses) assertFalse(f.owner.observeChange(submission.key, status))
        assertFalse(f.owner.observeChange(submission.key.copy(attempt = submission.key.attempt.copy(attemptRevision = 77)), f.pending))
        assertFalse(f.owner.observeChange(submission.key.copy(toStreamRevision = 3uL), f.pending))
        assertEquals(before, f.state)
    }

    @Test fun latchedRevisionAndPhaseCannotRegressAndDuplicateStatusIsIdempotent() {
        val f = Fixture()
        val submission = f.begin()
        assertTrue(f.owner.observeChange(submission.key, f.pending))
        val before = f.state
        assertTrue(f.owner.observeChange(submission.key, f.pending))
        assertEquals(before, f.state)
        assertFalse(f.owner.observeChange(submission.key, f.pending.copy(streamRevision = 3uL, toStreamRevision = 3uL)))
        assertFalse(f.owner.observeChange(submission.key, f.pending.copy(phase = CurrentStreamPhase.Preparing)))
        assertTrue(f.owner.observeChange(submission.key, f.applied))
        val applied = f.state
        assertTrue(f.owner.observeChange(submission.key, f.applied))
        assertFalse(f.owner.observeChange(submission.key, f.pending))
        assertEquals(applied, f.state)
    }

    @Test fun twoChangesUseIndependentRevisionsAndOldRepliesCannotTouchNewTransaction() {
        val f = Fixture()
        val first = f.begin()
        assertTrue(f.owner.observeChange(first.key, f.applied))
        assertEquals(2uL, f.state.currentStream?.streamRevision)
        assertFalse(f.state.capability.canChangeCurrent)
        val second = requireNotNull(f.owner.beginChange(f.target, StreamPreference(qualityPreset = null), otherId))
        assertEquals(2uL, second.key.fromStreamRevision)
        val before = f.state
        assertFalse(f.owner.observeChange(first.key, f.applied))
        assertEquals(first, f.owner.beginChange(f.target, selected, requestId))
        assertEquals(before, f.state)
        val next = appliedFor(f.applied, second, 3uL)
        assertTrue(f.owner.observeChange(second.key, next))
        assertEquals(3uL, f.state.currentStream?.streamRevision)
        assertEquals(8000u, f.state.currentStream?.options?.bitrateKbps)
        assertEquals(8000, f.state.submittedPreference?.bitrateKbps)
    }

    @Test fun previousHostSessionOrSinkCannotBeRelabeledAsANewAppliedStream() {
        val f = Fixture()
        val first = f.begin()
        assertTrue(f.owner.observeChange(first.key, f.applied))
        val second = requireNotNull(f.owner.beginChange(f.target, StreamPreference(qualityPreset = null), otherId))
        val next = appliedFor(f.applied, second, 3uL)
        val host = requireNotNull(next.observed.host)
        val staleHost = next.copy(observed = next.observed.copy(host = host.copy(sessionSerial = requireNotNull(f.applied.observed.host).sessionSerial)))
        val staleSink = next.copy(observed = next.observed.copy(decoder = f.applied.observed.decoder, firstPresented = f.applied.observed.firstPresented))
        assertFalse(f.owner.observeChange(second.key, staleHost))
        assertFalse(f.owner.observeChange(second.key, staleSink))
        assertTrue(f.owner.observeChange(second.key, next))
    }

    @Test fun allocatedButRejectedRevisionsCannotBeReused() {
        val f = Fixture()
        val first = f.begin()
        val rejected = CurrentStreamStatus.parse(CurrentStreamContractFixtures.unsupported).copy(
            outcome = CurrentStreamOutcome.Rejected, toStreamRevision = 2uL,
            error = CurrentStreamError("mode_not_supported", "prepare", "模式未通过实际验证", false))
        assertTrue(f.owner.observeChange(first.key, rejected))
        val second = requireNotNull(f.owner.beginChange(f.target, selected, otherId))
        assertFalse(f.owner.observeChange(second.key, f.pending.copy(requestId = otherId)))
        assertTrue(f.owner.observeChange(second.key, f.pending.copy(requestId = otherId, streamRevision = 3uL, toStreamRevision = 3uL)))
    }

    @Test fun strictAppliedMissingEvidenceCannotMutateOwner() {
        val f = Fixture()
        val submission = f.begin()
        val before = f.state
        assertFalse(f.owner.observeChange(submission.key, f.applied.copy(observed = f.applied.observed.copy(host = null))))
        assertFalse(f.owner.observeChange(submission.key, f.applied.copy(observed = f.applied.observed.copy(decoder = null))))
        assertFalse(f.owner.observeChange(submission.key, f.applied.copy(observed = f.applied.observed.copy(firstPresented = null))))
        assertEquals(before, f.state)
    }

    @Test fun retireBeforeAttachmentOrAfterPendingPreventsReattachmentAndLateApplied() {
        for (attach in listOf(false, true)) {
            val f = Fixture(attach = attach)
            val submission = if (attach) f.begin() else null
            submission?.let { assertTrue(f.owner.observeChange(it.key, f.pending)) }
            f.owner.retireCurrent(f.start.key)
            val before = f.state
            assertTrue(before.currentStreamRetired)
            assertFalse(f.owner.attachCurrent(f.start.key, f.target, 1uL))
            assertFalse(f.owner.bindCurrentOptions(f.start.key, f.initial))
            assertNull(f.owner.beginChange(f.target, selected, requestId))
            assertFalse(f.owner.streaming(f.start.key, f.target))
            submission?.let { assertFalse(f.owner.observeChange(it.key, f.applied)) }
            assertEquals(before, f.state)
        }
    }

    @Test fun failureAndClosedRetireButAReleasedNewAttemptGetsFreshState() {
        val f = Fixture()
        val first = f.begin()
        assertTrue(f.owner.failed(f.start.key, "真实停止"))
        assertFalse(f.owner.observeChange(first.key, f.applied))
        assertFalse(f.owner.attachCurrent(f.start.key, f.target, 1uL))
        assertTrue(f.owner.closed(f.start.key))
        assertFalse(f.owner.observeChange(first.key, f.applied))
        val next = f.owner.begin(f.authorization.copy(sessionId = "new-session"))
        f.owner.retireCurrent(f.start.key)
        assertFalse(f.state.currentStreamRetired)
        assertNull(f.state.currentChange)
        assertNull(f.state.currentStream)
        assertTrue(next.key.attemptRevision > f.start.key.attemptRevision)
    }

    @Test fun stoppingFailureLocksOutLateSuccessAndKeepsDiagnostics() {
        val f = Fixture()
        val submission = f.begin()
        val failure = CurrentStreamStatus.parse(CurrentStreamContractFixtures.failed)
        assertTrue(f.owner.observeChange(submission.key, failure))
        assertTrue(f.state.currentStreamRetired)
        assertEquals(failure, f.state.currentChange?.status)
        assertFalse(f.owner.observeChange(submission.key, f.applied))
        assertFalse(f.owner.attachCurrent(f.start.key, f.target, 2uL))
    }

    @Test fun defaultControllerSharesOwnerAndUnsupportedHasZeroTransportOrStateEffects() = runTest {
        val f = Fixture()
        var calls = 0
        val transport = object : CurrentStreamTransport {
            override suspend fun request(operation: String, payload: String): String {
                calls++
                error("C0默认拒绝不得发送任何请求")
            }
        }
        val controller = CurrentStreamConfigurationController(f.owner, transport)
        assertSame(f.owner.streamConfiguration, controller.streamConfiguration)
        assertNull(controller.inputBarrier)
        assertNull(f.owner.inputBarrier)
        val before = f.state
        repeat(2) { assertIs<StreamChangeResult.Unsupported>(controller.changeCurrent(f.target, selected)) }
        assertEquals(0, calls)
        assertEquals(before, f.state)
        assertFalse(f.state.capability.canChangeCurrent)
        assertIs<StreamChangeResult.SavedForNextStart>(controller.saveNextStart(selected))
        assertEquals(14000, f.state.nextPreference.bitrateKbps)
        assertEquals(0, calls)
        assertNull(f.state.currentChange)
    }

    @Test fun requestHistoryHasAnExplicitLimitAndKeepsOldIdsIdempotent() {
        val f = Fixture()
        val unsupported = CurrentStreamStatus.parse(CurrentStreamContractFixtures.unsupported)
        var first: CurrentStreamSubmission? = null
        repeat(256) { index ->
            val id = index.toString(16).padStart(32, '0')
            val submission = requireNotNull(f.owner.beginChange(f.target, selected, id))
            if (index == 0) first = submission
            assertTrue(f.owner.observeChange(submission.key, unsupported.copy(requestId = id)))
        }
        assertNull(f.owner.beginChange(f.target, selected, "f".repeat(32)))
        assertEquals(first, f.owner.beginChange(f.target, selected, "0".repeat(32)))
    }

    private class Fixture(attach: Boolean = true, bind: Boolean = true) {
        val applied = CurrentStreamStatus.parse(CurrentStreamContractFixtures.applied)
        val pending = CurrentStreamStatus.parse(CurrentStreamContractFixtures.pending)
        val target = applied.target
        val authorization = MediaAuthorization("route", "profile", applied.sessionId, "peer", "key", MediaRole.Client, 1uL, 9999)
        val owner = StreamConfigurationOwner()
        val start = owner.begin(authorization)
        val initial = requireNotNull(applied.requested).copy(bitrateKbps = 8000u)
        val state get() = owner.streamConfiguration.value
        init {
            assertTrue(owner.submitted(start.key, target))
            assertTrue(owner.streaming(start.key, target))
            if (attach) {
                assertTrue(owner.attachCurrent(start.key, target, 1uL))
                if (bind) assertTrue(owner.bindCurrentOptions(start.key, initial))
            }
        }
        fun begin(): CurrentStreamSubmission = requireNotNull(owner.beginChange(target, selected, requestId))
    }

    private fun appliedFor(base: CurrentStreamStatus, submission: CurrentStreamSubmission, revision: ULong): CurrentStreamStatus {
        val host = requireNotNull(base.observed.host)
        val decoder = requireNotNull(base.observed.decoder)
        val presented = requireNotNull(base.observed.firstPresented)
        return base.copy(requestId = submission.key.requestId, streamRevision = revision, appliedRevision = revision,
            fromStreamRevision = submission.key.fromStreamRevision, toStreamRevision = revision, requested = submission.options,
            observed = base.observed.copy(host = host.copy(rtspBudgetKbps = submission.options.bitrateKbps,
                rtspEncoderBitrateKbps = 6000u, accepted = host.accepted.copy(encoderBitrateBps = 6000000uL),
                actual = host.actual.copy(encoderBitrateBps = 6000000uL),
                sessionSerial = host.sessionSerial + 1uL, configRevision = host.configRevision + 1uL),
                decoder = decoder.copy(sinkInstance = decoder.sinkInstance + 1uL),
                firstPresented = presented.copy(sinkInstance = presented.sinkInstance + 1uL)))
    }

    private companion object {
        val selected = StreamPreference(bitrateKbps = 14000, qualityPreset = null)
        val requestId = "a".repeat(32)
        val otherId = "b".repeat(32)
    }
}
