// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.app

import kotlin.test.*

class MediaModelTest {
    @Test fun connectionAndDecodeNeverProduceFirstFrame() {
        val target = MediaTarget(1u, 1u)
        val received = jsonObject("""{"events":[{"context":{"media_id":1,"generation":1},"event":{"kind":"connection_started"}}],"next_after_seq":7}""")
        val state = MediaObservation(phase = "waiting_for_frame").events(received, target)
        assertFalse(state.firstFrame)
        assertEquals("正在等待第一帧画面", state.label)
        assertEquals(7uL, state.after)
    }
    @Test fun oldGenerationFrameCannotConnectNewWindow() {
        val received = jsonObject("""{"events":[{"context":{"media_id":1,"generation":1},"event":{"kind":"first_frame_presented"}}],"next_after_seq":9}""")
        assertFalse(MediaObservation().events(received, MediaTarget(2u, 1u)).firstFrame)
        assertTrue(MediaObservation().events(received, MediaTarget(1u, 1u)).firstFrame)
    }
    @Test fun snapshotRecoversActualPresentationAfterEventGap() {
        val decoded = jsonObject("""{"phase":"waiting_for_frame","statistics":{"frames_presented":0,"last_presented_monotonic_us":null},"error":null}""")
        assertFalse(MediaObservation().snapshot(decoded).firstFrame)
        val presented = jsonObject("""{"phase":"streaming","statistics":{"frames_presented":8,"last_presented_monotonic_us":9123},"error":null}""")
        assertTrue(MediaObservation().snapshot(presented).firstFrame)
    }
    @Test fun acceptedCountMustCoverEntireBatch() {
        val request = """{"schema_version":1,"media_id":1,"generation":1,"events":[{"kind":"release_all"},{"kind":"release_all"}]}"""
        verifyInputAccepted(request, """{"schema_version":1,"accepted_count":2}""")
        assertFails { verifyInputAccepted(request, """{"schema_version":1,"accepted_count":1}""") }
    }
    @Test fun largeIdsKeepAllBits() {
        val accepted = MediaTarget.accepted("""{"media_id":18446744073709551614,"generation":1}""")
        assertEquals("18446744073709551614", accepted.id.toString())
        assertEquals(accepted.id, jsonObject(accepted.json()).number("media_id"))
    }
}
