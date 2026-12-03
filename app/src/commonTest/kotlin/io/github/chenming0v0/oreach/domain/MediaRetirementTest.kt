// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.ui.desktop.DesktopModel
import io.github.chenming0v0.oreach.ui.integration.UiSnapshot
import io.github.chenming0v0.oreach.ui.phone.PhoneUiState
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class MediaRetirementTest {
    @Test fun peerClosureRetriesBusyCleanupWithoutAnotherUserAction() = runTest {
        val engine = MediaTestEngine()
        val port = MediaTestPort()
        val media = MediaStore(engine, this, port)
        backgroundScope.launch { media.observe() }
        media.authorized(MEDIA_AUTH); runCurrent()
        engine.snapshot = mediaSnapshot("closed")
        engine.stopBusy = true
        advanceTimeBy(250); runCurrent()
        assertTrue(media.state.value.stopping)
        assertTrue(media.state.value.retainsResources)
        assertFalse(media.state.value.stopBusy)
        assertEquals(0, port.releases)
        engine.stopBusy = false
        advanceTimeBy(1_000); runCurrent()
        assertFalse(media.state.value.retainsResources)
        assertEquals(MediaPhase.Closed, media.state.value.phase)
        assertEquals(1, port.releases)
        media.prepareNextStart()
        media.authorized(MEDIA_AUTH); runCurrent()
        assertEquals(2, port.starts.size)
        media.stop(); runCurrent()
    }

    @Test fun failedCancellationStillStopsNativeAndReleasesPlatformBeforeRetry() = runTest {
        for (failInterrupt in listOf(false, true)) {
            val delegate = MediaTestEngine()
            val port = MediaTestPort()
            var failing = true
            val engine = object : EnginePort by delegate {
                override suspend fun request(operation: String, payload: String): String {
                    if (!failInterrupt && failing && operation == "disconnect") throw InputFailure("timeout")
                    return delegate.request(operation, payload)
                }
            }
            val platform = object : MediaPlatformPort by port {
                override suspend fun interrupt(authorization: MediaAuthorization) {
                    port.interrupt(authorization)
                    if (failInterrupt && failing) throw InputFailure("busy")
                }
            }
            val media = MediaStore(engine, this, platform)
            val observer = backgroundScope.launch { media.observe() }
            media.authorized(MEDIA_AUTH); runCurrent()
            media.stop(); runCurrent()
            assertTrue(delegate.calls.any { it.first == "media.stop" })
            assertEquals(1, port.releases)
            assertTrue(media.state.value.retainsResources)
            assertFalse(media.state.value.stopBusy)
            assertFailsWith<IllegalStateException> { media.prepareNextStart() }
            failing = false
            advanceTimeBy(1_000); runCurrent()
            assertFalse(media.state.value.retainsResources)
            observer.cancel()
        }
    }

    @Test fun platformReleaseIsRetriedEvenWhenStartNeverReturnedATarget() = runTest {
        val port = MediaTestPort().apply { releaseBusy = true }
        val platform = object : MediaPlatformPort by port {
            override suspend fun start(authorization: MediaAuthorization): String = throw InputFailure("permission_denied")
        }
        val media = MediaStore(MediaTestEngine(), this, platform)
        backgroundScope.launch { media.observe() }
        media.authorized(MEDIA_AUTH); runCurrent()
        assertNull(media.state.value.target)
        assertTrue(media.state.value.retainsResources)
        assertEquals(1, port.releases)
        port.releaseBusy = false
        advanceTimeBy(1_000); runCurrent()
        assertFalse(media.state.value.retainsResources)
        assertEquals(2, port.releases)
    }

    @Test fun stopTimeoutKeepsOwnershipAndLaterClosureIsCollectedAutomatically() = runTest {
        val delegate = MediaTestEngine()
        val engine = object : EnginePort by delegate {
            override suspend fun request(operation: String, payload: String): String =
                if (operation == "media.stop") MEDIA_ACCEPTED else delegate.request(operation, payload)
        }
        val port = MediaTestPort()
        val media = MediaStore(engine, this, port)
        backgroundScope.launch { media.observe() }
        media.authorized(MEDIA_AUTH); runCurrent()
        delegate.snapshot = mediaSnapshot("stopping")
        media.stop(); runCurrent()
        advanceTimeBy(20_000); runCurrent()
        assertTrue(media.state.value.retainsResources)
        assertFalse(media.state.value.stopBusy)
        assertEquals(0, port.releases)
        delegate.snapshot = mediaSnapshot("closed")
        advanceTimeBy(1_000); runCurrent()
        assertFalse(media.state.value.retainsResources)
        assertEquals(1, port.releases)
    }

    @Test fun stoppedSessionLeavesBothScreensWhileCleanupStillOwnsResources() = runTest {
        val active = MediaUiState(authorization = MEDIA_AUTH, phase = MediaPhase.Streaming, firstFrame = true)
        for (ended in listOf(
            active.copy(stopping = true, stopBusy = true),
            active.copy(phase = MediaPhase.Stopping),
            active.copy(phase = MediaPhase.Closed),
        )) {
            val phone = PhoneUiState(this)
            val desktop = DesktopModel(this)
            val initial = UiSnapshot(media = active)
            phone.applySnapshot(initial); desktop.applySnapshot(initial)
            assertNotNull(phone.session); assertNotNull(desktop.session)
            assertTrue(desktop.sessionOpen)
            val stopped = initial.copy(media = ended)
            phone.applySnapshot(stopped); desktop.applySnapshot(stopped)
            assertFalse(stopped.liveClient)
            assertTrue(stopped.media.retainsResources)
            assertNull(phone.session); assertNull(desktop.session)
            assertFalse(desktop.sessionOpen)
            phone.applySnapshot(stopped); desktop.applySnapshot(stopped)
            assertNull(phone.session); assertNull(desktop.session)
            // 回收后，下一次明确授权仍会正常挂载页面。
            val next = initial.copy(media = active.copy(authorization = MEDIA_AUTH.copy(sessionId = "next")))
            phone.applySnapshot(next); desktop.applySnapshot(next)
            assertNotNull(phone.session); assertTrue(desktop.sessionOpen)
        }
    }
}
