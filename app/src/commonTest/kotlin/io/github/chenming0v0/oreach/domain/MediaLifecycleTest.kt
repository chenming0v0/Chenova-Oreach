// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class MediaLifecycleTest {
    @Test fun connectionStartedDecodedStatisticsAndPhaseAreNotFirstFrame() {
        val state = MediaUiState(authorization = MEDIA_AUTH).acceptOperation(parseObject(MEDIA_ACCEPTED))
        assertFalse(state.event(mediaEvent("connection_started")).firstFrame)
        assertFalse(state.event(mediaEvent("statistics")).firstFrame)
        assertEquals(MediaPhase.WaitingForFrame, state.snapshot(mediaSnapshot("streaming")).phase)
        assertFalse(state.snapshot(mediaSnapshot("streaming", 1u)).firstFrame)
        assertEquals(MediaPhase.Streaming, state.event(mediaEvent("first_frame_presented")).phase)
        assertTrue(state.snapshot(mediaSnapshot("streaming", 1u, 100u)).canControl)
    }

    @Test fun oldContextOrWrongPeerSessionDoesNotPresent() {
        val state = MediaUiState(authorization = MEDIA_AUTH).acceptOperation(parseObject(MEDIA_ACCEPTED))
        assertFalse(state.event(mediaEvent("first_frame_presented", id = 6u)).firstFrame)
        assertFailsWith<InputFailure> { state.event(mediaEvent("first_frame_presented", session = "other")) }
        assertFailsWith<InputFailure> { state.copy(wireMediaId = 10u).event(mediaEvent("first_frame_presented")) }
        assertFalse(state.copy(stopping = true).event(mediaEvent("first_frame_presented")).firstFrame)
        assertFalse(state.copy(phase = MediaPhase.Closed).event(mediaEvent("first_frame_presented")).firstFrame)
        assertEquals(MediaPhase.Stopping, state.snapshot(mediaSnapshot("stopping")).event(mediaEvent("first_frame_presented")).phase)
    }

    @Test fun stopInterruptsPermissionWaitAndReclaimsLateAcceptedOperation() = runTest {
        val engine = MediaTestEngine(); val port = MediaTestPort(); port.startWait = CompletableDeferred()
        val media = MediaStore(engine, this, port)
        media.authorized(MEDIA_AUTH); runCurrent()
        assertEquals(MediaPhase.AwaitingPermission, media.state.value.phase)
        media.stop(); runCurrent()
        assertEquals(1, port.interrupts); assertEquals(1, port.releases)
        assertTrue(engine.calls.any { it.first == "media.stop" && it.second.integer("media_id") == 7L })
        assertEquals(MediaPhase.Closed, media.state.value.phase); assertFalse(media.state.value.retainsResources)
    }

    @Test fun stopBusyKeepsTargetAndPlatformUntilSuccessfulRetry() = runTest {
        val engine = MediaTestEngine(); val port = MediaTestPort(); val media = MediaStore(engine, this, port)
        media.authorized(MEDIA_AUTH); runCurrent(); engine.stopBusy = true
        media.stop(); runCurrent()
        assertEquals(MediaPhase.Stopping, media.state.value.phase); assertEquals(MediaTarget(7u, 1u), media.state.value.target)
        assertEquals(MEDIA_AUTH, media.state.value.authorization); assertEquals(0, port.releases); assertFalse(media.state.value.stopBusy)
        assertFailsWith<InputFailure> { media.authorized(MEDIA_AUTH.copy(sessionId = "new")) }
        engine.stopBusy = false; media.stop(); runCurrent()
        assertEquals(1, port.releases); assertFalse(media.state.value.retainsResources)
    }

    @Test fun platformReleaseBusyDoesNotDropOwnershipAfterClosed() = runTest {
        val engine = MediaTestEngine(); val port = MediaTestPort(); port.releaseBusy = true
        val media = MediaStore(engine, this, port); media.authorized(MEDIA_AUTH); runCurrent()
        media.stop(); runCurrent()
        assertTrue(media.state.value.retainsResources); assertEquals(MediaPhase.Stopping, media.state.value.phase)
        port.releaseBusy = false; media.stop(); runCurrent()
        assertEquals(2, port.releases); assertFalse(media.state.value.retainsResources)
    }

    @Test fun logoutRevokesOnlyTheOwningProfileAndStopsMedia() = runTest {
        val engine = MediaTestEngine(); val port = MediaTestPort(); val media = MediaStore(engine, this, port)
        media.authorized(MEDIA_AUTH); runCurrent()
        val active = controlAccount().copy(loaded = true)
        media.updateAccount(active.copy(selectedId = "other")); runCurrent()
        assertEquals(0, port.interrupts)
        media.updateAccount(active.copy(identities = emptyList(), controls = emptyMap())); runCurrent()
        assertEquals(1, port.interrupts); assertFalse(media.state.value.retainsResources)
        assertTrue(engine.calls.any { it.first == "disconnect" })
    }

    @Test fun uiDetachDelegatesCleanupToApplicationOwner() = runTest {
        val engine = MediaTestEngine(); val port = MediaTestPort(); val media = MediaStore(engine, this, port)
        media.authorized(MEDIA_AUTH); runCurrent(); media.detach()
        assertTrue(port.detached); assertTrue(media.state.value.retainsResources); assertTrue(media.state.value.stopping)
    }

    @Test fun unsignedIdsNeverRoundThroughFloatingPoint() {
        val max = "18446744073709551615"
        val accepted = parseObject("""{"schema_version":1,"operation_id":$max,"media_id":$max,"generation":1}""")
        val state = MediaUiState(authorization = MEDIA_AUTH).acceptOperation(accepted)
        assertEquals(ULong.MAX_VALUE, state.target?.mediaId)
        assertEquals(max, state.target!!.payload().text("media_id"))
        assertFailsWith<InputFailure> { MediaUiState(authorization = MEDIA_AUTH).acceptOperation(parseObject(MEDIA_ACCEPTED.replace("\"media_id\":7", "\"media_id\":\"7\""))) }
    }

    @Test fun eventPaginationUsesNextCursorAndGapRefreshesSnapshot() = runTest {
        val engine = MediaTestEngine(); val media = MediaStore(engine, this, MediaTestPort())
        media.authorized(MEDIA_AUTH); runCurrent()
        engine.events = """{"schema_version":1,"events":[${mediaEvent("first_frame_presented")}],"oldest_seq":1,"latest_seq":8,"next_after_seq":1,"gap":true}"""
        val before = engine.calls.count { it.first == "media.snapshot" }
        media.refresh()
        assertEquals(before + 2, engine.calls.count { it.first == "media.snapshot" })
        assertTrue(media.state.value.firstFrame)
        engine.events = """{"schema_version":1,"events":[],"oldest_seq":1,"latest_seq":8,"next_after_seq":1,"gap":false}"""
        media.refresh()
        assertEquals(1L, engine.calls.last { it.first == "media.events" }.second.integer("after_seq"))
    }

    @Test fun hostActiveIsSharingAndNeverClientStreaming() {
        val host = MediaUiState(authorization = MEDIA_AUTH.copy(role = MediaRole.Host)).acceptOperation(parseObject(MEDIA_ACCEPTED))
        val active = host.snapshot(mediaSnapshot("host_active", role = "host"))
        assertEquals(MediaPhase.HostActive, active.phase); assertFalse(active.canControl); assertFalse(active.firstFrame)
        assertFailsWith<InputFailure> { active.event(mediaEvent("first_frame_presented")) }
    }
}
