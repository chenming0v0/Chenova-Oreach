// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import io.github.chenming0v0.oreach.domain.*
import kotlin.test.*

class RemoteStreamConfigurationTest {
    private fun configuration(fps: Int = 30): StreamConfigurationState {
        val modes = listOf(30, fps).distinct().flatMap { rate ->
            listOf(MediaRole.Host, MediaRole.Client).map { role ->
                StreamModeEvidence(StreamMode(1280, 720, rate), "avc-fixture", role,
                    StreamModeEvidenceLevel.ConfigureAccepted, "session-fixture", 1000)
            }
        }
        return StreamConfigurationState(capability = StreamConfigurationCapability(modes = modes, canConfigureNextStart = true))
    }
    private fun info(config: StreamConfigurationState = configuration()) = RemoteSessionInfo("主机",
        path = RemotePath("直连", "直连", RemoteSource.SERVER), streamConfiguration = config)

    @Test fun phoneAndDesktopUseSameFiveCandidatesWithExactEligibility() {
        val choices = remoteNextFpsChoices(configuration(120), true)
        assertEquals(listOf(30, 60, 90, 120, 144), choices.map { it.value })
        assertEquals(listOf(30, 120), choices.filter { it.enabled }.map { it.value })
        assertTrue(choices.filterNot { it.enabled }.all { it.reason != null })
        assertTrue(remoteNextFpsChoices(configuration(120), false).none { it.enabled })
    }

    @Test fun waitingForPermissionsCanLowerBothPreferencesBeforeAnyEvidence() {
        val config = StreamConfigurationState(nextPreference = StreamPreference(fps = 144, bitrateKbps = 500000, qualityPreset = null),
            capability = StreamConfigurationCapability(canConfigureNextStart = true))
        assertTrue(remoteNextFpsChoices(config, true).all { it.enabled })
        assertTrue(remoteNextQualityChoices(config, true).all { it.enabled })
        val saved = mutableListOf<StreamPreference>()
        val state = RemoteSessionState(info(config), RemoteSessionActions(stop = {}, saveNextStream = { value, _ -> saved += value }))
        state.saveNextFps(30)
        state.editNextBitrate(2000)
        assertNull(state.finishNextBitrate(true))
        assertEquals(30, saved.first().fps)
        assertEquals(2000, saved.last().bitrateKbps)
        assertNotNull(StreamConfigurationPolicy.validateForStart(saved.last(), config.capability))
    }

    @Test fun automaticQualityKeeps120EligibleAndRecomputesItsBudget() {
        val config = configuration(120).copy(nextPreference = StreamPreference(
            qualityPreset = StreamConfigurationPolicy.autoQuality,
            bitrateKbps = StreamConfigurationPolicy.defaultBitrateKbps(StreamMode(1280, 720, 30))))
        assertEquals(listOf(30, 120), remoteNextFpsChoices(config, true).filter { it.enabled }.map { it.value })
        val sent = mutableListOf<StreamPreference>()
        val state = RemoteSessionState(info(config), RemoteSessionActions(stop = {}, saveNextStream = { value, _ -> sent.add(value) }))
        state.saveNextFps(120)
        assertEquals(11059, sent.single().bitrateKbps)
        assertEquals(120, sent.single().fps)
        assertEquals(StreamConfigurationPolicy.autoQuality, sent.single().qualityPreset)
    }

    @Test fun originalQualityAndMaximumBudgetAreAvailableWithoutClamping() {
        val choices = remoteNextQualityChoices(configuration(), true)
        assertEquals(listOf("自动", "高清", "超清", "原画"), choices.filter { it.enabled }.map { it.value })
        assertNull(choices.single { it.value == "原画" }.reason)
        val sent = mutableListOf<StreamPreference>()
        val state = RemoteSessionState(info(), RemoteSessionActions(stop = {}, saveNextStream = { value, _ -> sent.add(value) }))
        state.saveNextQuality("原画")
        state.saveNextBitrate(500)
        assertEquals(listOf(30000, 500000), sent.map { it.bitrateKbps })
        assertEquals("原画", sent[0].qualityPreset); assertNull(sent[1].qualityPreset)
        state.editNextBitrate(500000)
        assertEquals(500000, state.nextBitrateDraft?.bitrateKbps)
        assertNull(state.finishNextBitrate(true))
        assertEquals(500000, sent.last().bitrateKbps)
        assertNull(state.notice)
    }

    @Test fun selectionsSaveNextPreferenceWithoutChangingCurrentOrInventingConfirmation() {
        val sent = mutableListOf<StreamPreference>()
        var currentWrites = 0
        val original = info(configuration(120)).copy(fps = 30, bitrateMbps = 8)
        val state = RemoteSessionState(original, RemoteSessionActions(stop = {}, saveNextStream = { value, _ -> sent.add(value) },
            setFps = { currentWrites++ }, setBitrate = { currentWrites++ }, setQuality = { currentWrites++ }))
        state.saveNextFps(120)
        state.saveNextQuality("超清")
        state.saveNextBitrate(14)
        assertEquals(3, sent.size)
        assertEquals(120, sent[0].fps)
        assertEquals(14000, sent[1].bitrateKbps)
        assertEquals("超清", sent[1].qualityPreset)
        assertEquals(14000, sent[2].bitrateKbps); assertNull(sent[2].qualityPreset)
        assertEquals(0, currentWrites); assertEquals(original, state.info)
        assertNull(state.info.streamConfiguration?.confirmed)
    }

    @Test fun unavailableModesAndOutOfRangeBudgetDoNotStopOrSubmit() {
        var stopped = 0
        val sent = mutableListOf<StreamPreference>()
        val state = RemoteSessionState(info(), RemoteSessionActions(stop = { stopped++ }, saveNextStream = { value, _ -> sent.add(value) }))
        state.saveNextFps(120); state.saveNextBitrate(501)
        assertTrue(sent.isEmpty()); assertEquals(0, stopped); assertFalse(state.stopRequested)
    }

    @Test fun missingPlatformCannotReportSavedSettings() {
        val state = RemoteSessionState(info(), RemoteSessionActions(stop = {}))
        state.saveNextQuality("超清")
        assertNotNull(state.notice)
        assertEquals(8000, state.info.streamConfiguration?.nextPreference?.bitrateKbps)
    }

    @Test fun nextPreferenceLabelsNeverBecomeMeasuredStatistics() {
        val next = configuration(120).copy(nextPreference = StreamPreference(fps = 120, bitrateKbps = 14000, qualityPreset = "超清"))
        val value = info(next)
        assertEquals("目标 120 帧 · 14 Mbps", value.nextStreamLabel)
        val lines = remoteStatisticsLines(value, RemoteRuntimeState(), RemoteStatistics())
        assertTrue("帧率：待采集" in lines)
        assertFalse(lines.any { "120" in it || "14 Mbps" in it })
        assertTrue("58.0 fps" in remoteStatisticsLines(value, RemoteRuntimeState(), RemoteStatistics(framesPerSecond = 58f)))
    }

    @Test fun confirmedStoreProjectionIsRequiredBeforeCheckmarkChanges() {
        val original = info()
        val state = RemoteSessionState(original, RemoteSessionActions(stop = {}, saveNextStream = { _, _ -> }))
        state.saveNextQuality("超清")
        assertEquals("高清", state.info.streamConfiguration?.nextPreference?.qualityPreset)
        val saved = original.copy(streamConfiguration = configuration().copy(nextPreference = StreamPreference(
            revision = 1, bitrateKbps = 14000, qualityPreset = "超清")))
        state.update(saved, RemoteRuntimeState(), RemoteStatistics())
        assertEquals("超清", state.info.streamConfiguration?.nextPreference?.qualityPreset)
        assertNull(state.info.streamConfiguration?.submittedPreference)
    }
}
