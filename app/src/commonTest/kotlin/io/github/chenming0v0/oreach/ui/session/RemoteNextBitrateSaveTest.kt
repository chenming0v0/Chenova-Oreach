// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import io.github.chenming0v0.oreach.domain.MediaRole
import io.github.chenming0v0.oreach.domain.StreamChangeResult
import io.github.chenming0v0.oreach.domain.StreamConfigurationCapability
import io.github.chenming0v0.oreach.domain.StreamConfigurationOwner
import io.github.chenming0v0.oreach.domain.StreamConfigurationPolicy
import io.github.chenming0v0.oreach.domain.StreamConfigurationState
import io.github.chenming0v0.oreach.domain.StreamMode
import io.github.chenming0v0.oreach.domain.StreamModeEvidence
import io.github.chenming0v0.oreach.domain.StreamModeEvidenceLevel
import io.github.chenming0v0.oreach.domain.StreamPreference
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RemoteNextBitrateSaveTest {
    @Test
    fun releasedBitrateWaitsForTheConfirmedPreference() = runTest {
        val owner = ownerWithAutomatic120()
        val initial = owner.streamConfiguration.value.nextPreference
        val fixture = Session(initial)
        val state = fixture.state
        state.editNextBitrate(12_000)
        state.editNextBitrate(16_000)
        state.applyCurrentStream()
        assertTrue(fixture.saved.isEmpty())
        assertTrue(fixture.applied.isEmpty())

        assertNull(state.finishNextBitrate(commit = true))
        assertTrue(state.nextBitrateSaving)
        assertFalse(state.nextBitrateDragging)
        val request = fixture.saved.single()
        assertEquals(initial.copy(bitrateKbps = 16_000, qualityPreset = null), request)

        fixture.backfill(initial, elapsed = 1)
        state.finishNextBitrate(commit = false)
        state.editNextBitrate(18_000)
        state.saveNextQuality("超清")
        state.applyCurrentStream()
        assertEquals(listOf(request), fixture.saved)
        assertEquals(request, state.nextBitrateDraft)
        assertTrue(fixture.applied.isEmpty())

        assertIs<StreamChangeResult.SavedForNextStart>(owner.saveNextStart(request))
        val confirmed = owner.streamConfiguration.value.nextPreference
        fixture.backfill(confirmed)
        assertFalse(state.nextBitrateSaving)
        assertNull(state.nextBitrateDraft)
        state.applyCurrentStream()
        assertEquals(listOf(confirmed), fixture.applied)
    }

    @Test
    fun rejectedWriteReleasesTheDraftWhenTheCompetingVersionReturns() = runTest {
        val owner = ownerWithAutomatic120()
        val initial = owner.streamConfiguration.value.nextPreference
        val fixture = Session(initial)
        val state = fixture.state
        state.editNextBitrate(16_000)
        state.finishNextBitrate(commit = true)
        val request = fixture.saved.single()

        assertIs<StreamChangeResult.SavedForNextStart>(owner.saveNextStart(initial.copy(bitrateKbps = 14_000, qualityPreset = "超清")))
        assertIs<StreamChangeResult.Failed>(owner.saveNextStart(request))
        val competing = owner.streamConfiguration.value.nextPreference
        state.applyCurrentStream()
        assertTrue(fixture.applied.isEmpty())
        fixture.backfill(competing)
        assertNull(state.nextBitrateDraft)
        state.applyCurrentStream()
        assertEquals(listOf(competing), fixture.applied)
    }

    @Test
    fun storageFailureUnlocksBitrateWithoutWaitingForANewRevision() {
        val fixture = Session(StreamPreference())
        val state = fixture.state
        state.editNextBitrate(80_000)
        state.finishNextBitrate(commit = true)
        assertTrue(state.nextBitrateSaving)
        requireNotNull(fixture.rejectSave).invoke()
        assertNull(state.nextBitrateDraft)
        state.editNextBitrate(60_000)
        state.finishNextBitrate(commit = true)
        assertEquals(listOf(80_000, 60_000), fixture.saved.map { it.bitrateKbps })
    }

    @Test
    fun cancellationAndARevisionChangeDuringDragDoNotSubmit() {
        val initial = StreamPreference(qualityPreset = null)
        val fixture = Session(initial)
        val state = fixture.state
        state.editNextBitrate(12_000)
        assertNull(state.finishNextBitrate(commit = false))
        assertNull(state.nextBitrateDraft)
        state.editNextBitrate(initial.bitrateKbps)
        assertNull(state.finishNextBitrate(commit = true))

        state.editNextBitrate(16_000)
        fixture.backfill(initial.copy(revision = 1, bitrateKbps = 14_000, qualityPreset = "超清"))
        assertEquals("配置已更新，请重新选择", state.finishNextBitrate(commit = true))
        assertNull(state.nextBitrateDraft)
        assertTrue(fixture.saved.isEmpty())
    }

    private suspend fun ownerWithAutomatic120(): StreamConfigurationOwner {
        val owner = StreamConfigurationOwner()
        val auto = StreamPreference(fps = 120, qualityPreset = StreamConfigurationPolicy.autoQuality,
            bitrateKbps = StreamConfigurationPolicy.defaultBitrateKbps(StreamMode(1280, 720, 120)))
        assertIs<StreamChangeResult.SavedForNextStart>(owner.saveNextStart(auto))
        return owner
    }

    private class Session(preference: StreamPreference) {
        private val config = StreamConfigurationState(nextPreference = preference, capability = StreamConfigurationCapability(
            modes = listOf(MediaRole.Host, MediaRole.Client).map { role ->
                StreamModeEvidence(preference.mode, "avc-fixture", role, StreamModeEvidenceLevel.ConfigureAccepted, "session-fixture", 1000)
            },
            canConfigureNextStart = true,
            canChangeCurrent = true,
        ))
        val saved = mutableListOf<StreamPreference>()
        val applied = mutableListOf<StreamPreference>()
        var rejectSave: (() -> Unit)? = null
        val state = RemoteSessionState(
            RemoteSessionInfo("主机", path = RemotePath("直连", "直连", RemoteSource.SERVER), streamConfiguration = config),
            RemoteSessionActions(stop = {}, saveNextStream = { value, rejected ->
                saved.add(value)
                rejectSave = rejected
            }, changeCurrentStream = { applied.add(it) }),
            RemoteRuntimeState(active = true, watchOnly = false),
        )

        fun backfill(preference: StreamPreference, elapsed: Long = state.runtime.elapsedSeconds) {
            state.update(state.info.copy(streamConfiguration = config.copy(nextPreference = preference)),
                state.runtime.copy(elapsedSeconds = elapsed), state.statistics)
        }
    }
}
