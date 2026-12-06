// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.coroutines.test.runTest
import kotlin.test.*

class LiveBitrateTest {
    @Test fun bitrateEditsKeepInputSurfaceAndStreamRevision() = runTest {
        val f = CurrentStreamControllerFixture(liveBitrate = true)
        val controller = f.controller()
        val token = requireNotNull(controller.inputBarrier?.capture(f.target))
        for (value in listOf(f.selected, StreamPreference())) {
            assertEquals(StreamChangeResult.AppliedInPlace, controller.applyPreference(f.target, value))
            assertEquals(value.bitrateKbps.toUInt(), f.state.currentStream?.options?.bitrateKbps)
            assertEquals(token, controller.inputBarrier?.capture(f.target))
        }
        assertEquals(listOf("media.bitrate.set", "media.bitrate.set"), f.operations())
        assertEquals(1uL, f.state.currentStream?.streamRevision)
        assertNull(f.state.currentChange)
    }

    @Test fun unacknowledgedBitrateNeverStopsOrRestartsTheStream() = runTest {
        val f = CurrentStreamControllerFixture(liveBitrate = true)
        f.bitrateReply = "pending"
        val result = f.controller(timeoutMillis = 35).applyPreference(f.target, f.selected)
        assertIs<StreamChangeResult.Failed>(result)
        assertTrue(f.operations().all { it in setOf("media.bitrate.set", "media.bitrate.status") })
        assertFalse(f.state.currentStreamRetired)
        assertEquals(f.initial, f.state.currentStream?.options)
    }

    @Test fun explicitUnsupportedUsesExistingSessionSwitch() = runTest {
        val f = CurrentStreamControllerFixture(liveBitrate = true)
        f.bitrateReply = "unsupported"
        val result = assertIs<StreamChangeResult.Current>(f.controller().applyPreference(f.target, f.selected))
        assertIs<CurrentStreamChangeResult.Applied>(result.result)
        assertEquals(listOf("media.bitrate.set", "media.stream.status", "media.input", "media.stream.change"), f.operations())
    }

    @Test fun waitingForFirstFrameLowersTheLiveBudgetWithoutChangingTheSubmittedFrameRate() = runTest {
        val f = CurrentStreamControllerFixture()
        val owner = StreamConfigurationOwner()
        val start = owner.begin(f.authorization)
        owner.submitted(start.key, f.target, f.initial)
        val controller = CurrentStreamConfigurationController(owner, f.transport, enabled = true)
        val lower = StreamPreference(fps = 60, bitrateKbps = 2000, qualityPreset = null)
        assertEquals(StreamChangeResult.AppliedInPlace, controller.changeWaitingBitrate(f.target, lower))
        assertEquals(listOf("media.bitrate.capability", "media.bitrate.set"), f.operations())
        assertEquals(8000, owner.streamConfiguration.value.submittedPreference?.bitrateKbps)
        owner.streaming(start.key, f.target)
        owner.attachCurrent(start.key, f.target, 1uL)
        assertTrue(owner.bindCurrentOptions(start.key, f.initial, liveBitrate = true))
        assertEquals(f.initial.copy(bitrateKbps = 2000u), owner.streamConfiguration.value.currentStream?.options)
    }
}
