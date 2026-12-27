// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlin.time.ExperimentalTime::class)
package io.github.chenming0v0.oreach.ui.remotemount

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.session.*
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.TestTimeSource
import kotlin.time.Duration.Companion.seconds

class RemoteMediaTelemetryTest {
    private val clock = TestTimeSource()
    private var state = MediaUiState(authorization = MEDIA_AUTH).acceptOperation(parseObject(MEDIA_ACCEPTED))
    private fun receive(bytes: Long, time: Long, route: String = "tailnet", width: Int = 1280, height: Int = 720, instance: Int = 1) {
        val raw = mediaSnapshot("streaming", 30u, 1_000_000u)
        val reception = buildJsonObject {
            put("stream_instance", instance); put("video_bytes", bytes); put("sample_monotonic_us", time)
            put("width", width); put("height", height); put("round_trip_ms", 37); put("packet_loss_percent", 1.25)
        }
        val display = buildJsonObject {
            put("display_id", "DISPLAY2"); put("name", "主显示器"); put("width", 2560); put("height", 1440)
            put("scale_milli", 1500); put("virtual_display", false)
        }
        state = state.snapshot(JsonObject(raw + mapOf("display" to display,
            "route" to buildJsonObject { put("kind", route) },
            "statistics" to JsonObject(raw.getValue("statistics").jsonObject + ("reception" to reception)))), clock.markNow())
    }
    private fun ui() = UiSnapshot(media = state)

    @Test fun realSamplesPopulateEveryPreviouslyMissingField() {
        receive(100_000, 1_000_000)
        assertNull(ui().remoteStatistics().bitrateMbps)
        clock += 1.seconds
        receive(1_100_000, 2_000_000)
        val stats = ui().remoteStatistics()
        assertEquals(8f, stats.bitrateMbps)
        assertEquals(37, stats.roundTripMs)
        assertEquals(1.25f, stats.packetLossPercent)
        assertEquals("1280 × 720", stats.resolution)
        assertEquals("Tailscale · 路径待确认", stats.transport)
        val display = assertNotNull(ui().remoteInfo().display)
        assertEquals("主显示器", display.name)
        assertEquals(2560, display.width)
        assertEquals(150, display.scalePercent)
        assertFalse(display.virtual)
        assertTrue(remoteStatisticsLines(ui().remoteInfo(), RemoteRuntimeState(), stats).none { "待采集" in it && !it.startsWith("帧率") })
    }

    @Test fun duplicateSamplesExpireAndStreamRestartResetsTheBitrateBaseline() {
        receive(100_000, 1_000_000); clock += 1.seconds; receive(1_100_000, 2_000_000)
        clock += 3.seconds; receive(1_100_000, 2_000_000)
        assertNull(ui().remoteStatistics().bitrateMbps)
        assertNull(ui().remoteStatistics().roundTripMs)
        receive(20_000, 5_000_000, "quic", 1920, 1080)
        assertNull(ui().remoteStatistics().bitrateMbps)
        clock += 1.seconds; receive(520_000, 6_000_000, "quic", 1920, 1080)
        assertEquals(4f, ui().remoteStatistics().bitrateMbps)
        assertEquals("1920 × 1080", ui().remoteStatistics().resolution)
        assertEquals("QUIC", ui().remoteStatistics().transport)
    }

    @Test fun restartedDecoderWithLargerFirstFrameCannotReusePreviousBytes() {
        receive(100, 1_000_000); clock += 1.seconds; receive(200, 2_000_000)
        receive(900_000, 3_000_000, instance = 2)
        assertNull(ui().remoteStatistics().bitrateMbps)
    }

    @Test fun oldMediaTargetAndStoppedSessionsDoNotExposeLiveSamples() {
        receive(100_000, 1_000_000); clock += 1.seconds; receive(1_100_000, 2_000_000)
        val ready = state
        state = ready.copy(target = MediaTarget(88u, 1u))
        assertNull(ui().remoteStatistics().bitrateMbps); assertNull(ui().remoteInfo().display)
        state = ready.copy(stopping = true)
        assertNull(ui().remoteStatistics().roundTripMs)
        state = ready.copy(viewOnly = true)
        assertEquals(8f, ui().remoteStatistics().bitrateMbps)
    }

    @Test fun displaySettingsReachTheExistingSurfaceAndPipUsesFit() {
        val remote = RemoteSessionState(RemoteSessionInfo("PC", path = RemotePath("LAN", "direct", RemoteSource.SERVER)),
            RemoteSessionActions(stop = {}, displayOptionsAvailable = true))
        remote.displayMode = RemoteDisplayMode.FILL
        remote.notchAdaptive = false
        val options = remoteSurfaceOptions(remote, focused = true)
        assertEquals(RemoteDisplayMode.FILL, options.displayMode)
        assertFalse(options.avoidDisplayCutout)
        assertEquals(RemoteDisplayMode.FIT, options.forPresentation(RemoteRuntimeState(pictureInPicture = true)).displayMode)
    }
}
