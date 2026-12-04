// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class, kotlin.time.ExperimentalTime::class)
package io.github.chenming0v0.oreach.ui.remotemount

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.session.RemoteStatistics
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class RemotePresentedFrameRateTest {
    @Test fun actualPresentedSamplesReachUiAt30And120And144Fps() {
        for (fps in listOf(30, 120, 144)) {
            val samples = Samples()
            samples.receive(200u, 10_000_000u)
            assertNull(samples.statistics().framesPerSecond)
            samples.clock += 40.milliseconds
            samples.receive(200uL + (fps / 2).toULong(), 10_500_000u)
            assertEquals(fps.toFloat(), samples.statistics().framesPerSecond)
            assertTrue(samples.state.canPresent)
            assertTrue(samples.state.canControl)
            assertUnavailableOtherStatistics(samples.statistics())
        }
    }

    @Test fun pollingIntervalsAndWallClockDoNotSupplyTheRate() {
        val samples = Samples()
        samples.receive(10u, 1_000_000u)
        samples.clock += 1.milliseconds
        samples.receive(82u, 1_500_000u)
        assertEquals(144f, samples.statistics().framesPerSecond)
        samples.clock += 1_400.milliseconds
        samples.receive(118u, 1_750_000u)
        assertEquals(144f, samples.statistics().framesPerSecond)
        for (wallClock in listOf(0L, Long.MAX_VALUE, -1L)) {
            assertEquals(144f, UiSnapshot(media = samples.state, nowMillis = wallClock).remoteStatistics().framesPerSecond)
        }
    }

    @Test fun duplicateSnapshotsExpireWithoutExtendingTheLastProgress() {
        val samples = readySamples()
        samples.clock += 1_999.milliseconds
        samples.receive(130u, 2_000_000u)
        assertEquals(30f, samples.statistics().framesPerSecond)
        samples.clock += 1.milliseconds
        assertNull(samples.statistics().framesPerSecond)
        repeat(3) {
            samples.receive(130u, 2_000_000u)
            assertNull(samples.statistics().framesPerSecond)
            samples.clock += 1.seconds
        }
        samples.receive(160u, 7_000_000u)
        assertNull(samples.statistics().framesPerSecond)
        samples.receive(190u, 8_000_000u)
        assertEquals(30f, samples.statistics().framesPerSecond)
    }

    @Test fun rolledBackOrNonIncreasingPairsClearThePreviousRate() {
        val invalidPairs = listOf(120uL to 3_000_000uL, 160uL to 1_500_000uL,
            160uL to 2_000_000uL, 130uL to 3_000_000uL)
        for ((frames, time) in invalidPairs) {
            val samples = readySamples()
            samples.receive(frames, time)
            assertNull(samples.statistics().framesPerSecond)
            samples.receive(frames + 30uL, time + 1_000_000uL)
            assertEquals(30f, samples.statistics().framesPerSecond)
        }
        val reset = readySamples()
        reset.receive(0u, 3_000_000u)
        assertNull(reset.statistics().framesPerSecond)
        reset.receive(30u, 4_000_000u)
        assertNull(reset.statistics().framesPerSecond)
        reset.receive(60u, 5_000_000u)
        assertEquals(30f, reset.statistics().framesPerSecond)
    }

    @Test fun missingOrNonNumericPresentationTimeRequiresANewBaseline() {
        for (time in listOf(null, JsonNull, JsonPrimitive("3000000"), JsonPrimitive(-1))) {
            val samples = readySamples()
            val raw = samples.raw(160u, 3_000_000u)
            val statistics = raw.getValue("statistics").jsonObject.toMutableMap()
            if (time == null) statistics.remove("last_presented_monotonic_us")
            else statistics["last_presented_monotonic_us"] = time
            samples.receive(JsonObject(raw + ("statistics" to JsonObject(statistics))))
            assertNull(samples.statistics().framesPerSecond)
            samples.receive(190u, 4_000_000u)
            assertNull(samples.statistics().framesPerSecond)
            samples.receive(220u, 5_000_000u)
            assertEquals(30f, samples.statistics().framesPerSecond)
        }
    }

    @Test fun decodedCountsAndFirstFrameEventsCannotInventAFpsSample() {
        val samples = Samples()
        samples.receive(0u, null)
        assertFalse(samples.state.firstFrame)
        assertFalse(samples.state.canPresent)
        assertNull(samples.statistics().framesPerSecond)
        samples.state = samples.state.event(mediaEvent("first_frame_presented"))
        assertTrue(samples.state.canPresent)
        assertNull(samples.statistics().framesPerSecond)
        samples.receive(1u, 1_000_000u)
        assertNull(samples.statistics().framesPerSecond)
        samples.receive(31u, 2_000_000u)
        assertEquals(30f, samples.statistics().framesPerSecond)
    }

    @Test fun snapshotsFromAnotherContextAreRejectedBeforeSampling() {
        val replacements = listOf("session_id" to JsonPrimitive("other"), "media_id" to JsonPrimitive(8),
            "generation" to JsonPrimitive(2), "wire_media_id" to JsonPrimitive(10))
        for ((key, value) in replacements) {
            val samples = readySamples()
            val raw = samples.raw(250u, 3_000_000u)
            val context = JsonObject(raw.getValue("context").jsonObject + (key to value))
            assertFailsWith<InputFailure> { samples.receive(JsonObject(raw + ("context" to context))) }
            assertEquals(30f, samples.statistics().framesPerSecond)
            assertEquals(130uL, samples.state.framesPresented)
        }
    }

    @Test fun changedSessionTargetGenerationOrWireCannotReuseOldSamples() {
        val changes: List<(MediaUiState) -> MediaUiState> = listOf(
            { it.copy(authorization = MEDIA_AUTH.copy(sessionId = "reconnected")) },
            { it.copy(target = MediaTarget(8u, 1u)) },
            { it.copy(authorization = MEDIA_AUTH.copy(generation = 2u), target = MediaTarget(7u, 2u)) },
            { it.copy(wireMediaId = 10u) },
        )
        for (change in changes) {
            val samples = readySamples()
            samples.state = change(samples.state)
            assertNull(samples.statistics().framesPerSecond)
            samples.receive(250u, 3_000_000u)
            assertNull(samples.statistics().framesPerSecond)
            samples.receive(394u, 4_000_000u)
            assertEquals(144f, samples.statistics().framesPerSecond)
        }
    }

    @Test fun stoppingErrorsAndNonStreamingSnapshotsHideAndClearTheRate() {
        val samples = readySamples()
        for (state in listOf(samples.state.copy(stopping = true), samples.state.copy(stopBusy = true),
            samples.state.copy(phase = MediaPhase.Stopping), samples.state.copy(phase = MediaPhase.Closed),
            samples.state.copy(notice = noticeForCode("invalid_response")))) {
            assertNull(UiSnapshot(media = state).remoteStatistics().framesPerSecond)
        }
        for (phase in listOf("stopping", "closed", "waiting_for_frame", "negotiating")) {
            val paused = readySamples()
            paused.receive(160u, 3_000_000u, phase)
            assertNull(paused.statistics().framesPerSecond)
            paused.receive(190u, 4_000_000u)
            assertNull(paused.statistics().framesPerSecond)
        }
        samples.state = samples.state.copy(stopping = true)
        samples.receive(160u, 3_000_000u)
        assertEquals(MediaPhase.Stopping, samples.state.phase)
        assertFalse(samples.state.canControl)
        assertEquals(MEDIA_AUTH, samples.state.authorization)
        assertNull(samples.statistics().framesPerSecond)
    }

    @Test fun viewingKeepsRealStatisticsAndHostSharingDoesNotReportClientFps() {
        val samples = readySamples()
        val watch = samples.state.copy(viewOnly = true)
        assertTrue(watch.canPresent)
        assertFalse(watch.canControl)
        assertEquals(30f, UiSnapshot(media = watch, mode = UiSessionMode.View).remoteStatistics().framesPerSecond)
        val host = Samples()
        host.state = host.state.copy(authorization = MEDIA_AUTH.copy(role = MediaRole.Host))
        host.receive(100u, 1_000_000u, "host_active")
        host.receive(130u, 2_000_000u, "host_active")
        assertFalse(host.state.canPresent)
        assertNull(host.statistics().framesPerSecond)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun storeRefreshStopAndReconnectReachTheFormalProjection() = runTest {
        val engine = MediaTestEngine().apply { snapshot = mediaSnapshot("streaming", 100u, 1_000_000u) }
        val port = MediaTestPort()
        val media = MediaStore(engine, this, port)
        fun statistics() = UiSnapshot(media = media.state.value).remoteStatistics()
        media.authorized(MEDIA_AUTH)
        runCurrent()
        assertNull(statistics().framesPerSecond)
        engine.snapshot = mediaSnapshot("streaming", 130u, 2_000_000u)
        media.refresh()
        assertEquals(30f, statistics().framesPerSecond)
        assertUnavailableOtherStatistics(statistics())
        media.stop()
        assertTrue(media.state.value.stopping)
        assertTrue(media.state.value.retainsResources)
        assertNull(statistics().framesPerSecond)
        runCurrent()
        assertEquals(MediaPhase.Closed, media.state.value.phase)
        assertFalse(media.state.value.retainsResources)
        assertEquals(1, port.releases)
        engine.snapshot = mediaSnapshot("streaming", 1_000u, 10_000_000u)
        media.authorized(MEDIA_AUTH)
        runCurrent()
        assertNull(statistics().framesPerSecond)
        engine.snapshot = mediaSnapshot("streaming", 1_144u, 11_000_000u)
        media.refresh()
        assertEquals(144f, statistics().framesPerSecond)
        media.detach()
        assertTrue(port.detached)
        assertNull(statistics().framesPerSecond)
        media.stop()
        runCurrent()
        assertEquals(2, port.releases)
    }

    private fun readySamples() = Samples().apply {
        receive(100u, 1_000_000u)
        receive(130u, 2_000_000u)
        assertEquals(30f, statistics().framesPerSecond)
    }

    private fun assertUnavailableOtherStatistics(value: RemoteStatistics) {
        assertNull(value.bitrateMbps)
        assertNull(value.roundTripMs)
        assertNull(value.packetLossPercent)
        assertNull(value.resolution)
        assertNull(value.transport)
        assertNull(value.network)
    }

    private class Samples {
        val clock = TestTimeSource()
        var state = MediaUiState(authorization = MEDIA_AUTH).acceptOperation(parseObject(MEDIA_ACCEPTED))
        fun statistics() = UiSnapshot(media = state).remoteStatistics()
        fun receive(frames: ULong, time: ULong?, phase: String = "streaming") = receive(raw(frames, time, phase))
        fun receive(value: JsonObject) { state = state.snapshot(value, clock.markNow()) }
        fun raw(frames: ULong, time: ULong?, phase: String = "streaming"): JsonObject {
            val auth = requireNotNull(state.authorization)
            val target = requireNotNull(state.target)
            val raw = mediaSnapshot(phase, frames, time, if (auth.role == MediaRole.Client) "client" else "host")
            val context = buildJsonObject {
                put("session_id", auth.sessionId)
                put("media_id", JsonPrimitive(target.mediaId))
                put("generation", JsonPrimitive(target.generation))
                put("wire_media_id", JsonPrimitive(state.wireMediaId ?: 9uL))
            }
            val statistics = JsonObject(raw.getValue("statistics").jsonObject + mapOf(
                "frames_decoded" to JsonPrimitive(frames + 10_000uL), "frames_received" to JsonPrimitive(frames + 20_000uL)))
            return JsonObject(raw + mapOf("context" to context, "statistics" to statistics))
        }
    }
}
