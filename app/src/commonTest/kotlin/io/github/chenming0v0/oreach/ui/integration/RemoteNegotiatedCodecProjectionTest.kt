// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.session.*
import kotlin.test.*

class RemoteNegotiatedCodecProjectionTest {
    private val authorization = MediaAuthorization("route", "profile", "session", "peer", "key", MediaRole.Client, 7u, 2000)
    private val target = MediaTarget(10u, authorization.generation)
    private val attempt = StreamAttemptKey(authorization.sessionId, authorization.generation, 2, target)
    private val options = CurrentStreamOptions(1280, 720, 30, 8000u, "hevc", 8, false, "muted", 1024)
    private val current = CurrentStreamAttachment(attempt, target, 1u, options)
    private val configuration = StreamConfigurationState(
        nextPreference = StreamPreference(codec = "av1"),
        submittedPreference = StreamPreference(codec = "h264"),
        attempt = attempt, phase = StreamConfigurationPhase.StreamingUnconfirmed, currentStream = current,
    )
    private val presented = MediaUiState(authorization = authorization, target = target,
        phase = MediaPhase.Streaming, firstFrame = true, streamConfiguration = configuration)
    private val info = RemoteSessionInfo("主机", path = RemotePath("当前线路", "直连", RemoteSource.SERVER))

    @Test fun presentedSessionShowsItsBoundCodecNotEditablePreferences() {
        for ((codec, label) in listOf("h264" to "H.264", "hevc" to "H.265", "av1" to "AV1")) {
            for (phase in listOf(StreamConfigurationPhase.StreamingUnconfirmed, StreamConfigurationPhase.Confirmed)) {
                val media = presented.copy(streamConfiguration = configuration.copy(phase = phase,
                    currentStream = current.copy(options = options.copy(codec = codec))))
                val stats = UiSnapshot(media = media).remoteStatistics()
                assertEquals(codec, stats.negotiatedCodec)
                val lines = remoteStatisticsLines(info, RemoteRuntimeState(), stats)
                assertEquals(listOf("本次协商：$label"), lines.filter { it.startsWith("本次协商：") })
            }
        }
        assertEquals("hevc", UiSnapshot(media = presented.copy(viewOnly = true)).remoteStatistics().negotiatedCodec)
    }

    @Test fun missingBoundEvidenceNeverFallsBackToSubmittedOrNextPreference() {
        val missing = listOf(
            presented.copy(authorization = null),
            presented.copy(target = null),
            presented.copy(streamConfiguration = configuration.copy(attempt = null)),
            presented.copy(streamConfiguration = configuration.copy(currentStream = null)),
            presented.copy(streamConfiguration = configuration.copy(currentStream = current.copy(options = null))),
            presented.copy(streamConfiguration = configuration.copy(currentStream = current.copy(streamRevision = 0u))),
        )
        missing.forEach(::assertNoNegotiatedCodec)
    }

    @Test fun firstFrameAndLivePresentationAreRequiredEvenWhenOptionsAreKnown() {
        val notPresenting = listOf(
            presented.copy(firstFrame = false),
            presented.copy(phase = MediaPhase.WaitingForFrame),
            presented.copy(phase = MediaPhase.Closed),
            presented.copy(stopping = true),
            presented.copy(stopBusy = true),
            presented.copy(notice = Notice("timeout", "会话已超时")),
            presented.copy(authorization = authorization.copy(role = MediaRole.Host)),
        ) + listOf(StreamConfigurationPhase.Starting, StreamConfigurationPhase.Submitted,
            StreamConfigurationPhase.Failed, StreamConfigurationPhase.Closed).map {
            presented.copy(streamConfiguration = configuration.copy(phase = it))
        }
        notPresenting.forEach(::assertNoNegotiatedCodec)
    }

    @Test fun switchingRetiredAndStaleAttemptsCannotDisplayThePreviousCodec() {
        val change = CurrentStreamChange(CurrentStreamSubmission(CurrentStreamKey(attempt, target,
            "0123456789abcdef0123456789abcdef", 1u, 2u), options))
        assertTrue(change.pending)
        val stale = listOf(
            presented.copy(streamConfiguration = configuration.copy(currentChange = change)),
            presented.copy(streamConfiguration = configuration.copy(currentStreamRetired = true)),
            presented.copy(authorization = authorization.copy(sessionId = "next-session")),
            presented.copy(authorization = authorization.copy(generation = 8u)),
            presented.copy(target = target.copy(mediaId = 11u)),
            presented.copy(target = target.copy(generation = 8u)),
            presented.copy(streamConfiguration = configuration.copy(attempt = attempt.copy(sessionId = "previous-session"))),
            presented.copy(streamConfiguration = configuration.copy(attempt = attempt.copy(authorizationGeneration = 6u))),
            presented.copy(streamConfiguration = configuration.copy(attempt = attempt.copy(target = target.copy(mediaId = 11u)))),
            presented.copy(streamConfiguration = configuration.copy(currentStream = current.copy(target = target.copy(mediaId = 11u)))),
            presented.copy(streamConfiguration = configuration.copy(currentStream = current.copy(attempt = attempt.copy(attemptRevision = 1)))),
        )
        stale.forEach(::assertNoNegotiatedCodec)
    }

    @Test fun statisticsIgnoreUnknownTokensAndPreserveOtherDetails() {
        for (codec in listOf(null, "h265", "AV1", "unknown")) {
            val lines = remoteStatisticsLines(info, RemoteRuntimeState(), RemoteStatistics(
                negotiatedCodec = codec, network = "网络详情"))
            assertFalse(lines.any { it.startsWith("本次协商：") })
            assertEquals("网络详情", lines.last())
        }
    }

    private fun assertNoNegotiatedCodec(media: MediaUiState) {
        val stats = UiSnapshot(media = media).remoteStatistics()
        assertNull(stats.negotiatedCodec)
        assertFalse(remoteStatisticsLines(info, RemoteRuntimeState(), stats).any { it.startsWith("本次协商：") })
    }
}
