// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import io.github.chenming0v0.oreach.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class WindowsMediaPlatformPortTest {
    @Test fun surfaceExistsBeforeStartAndRawAcceptedIsReturned() = runTest {
        val f = SharedMediaFixture(this)
        assertEquals(f.accepted, f.start())
        assertTrue(f.calls.indexOf("surface-ready") < f.calls.indexOf("start:17:31"))
        assertFalse(f.surface.active())
        assertFalse(f.port.state.value.volumeAvailable)
        assertNull(f.port.state.value.pairingPin)
        f.port.release(f.auth)
        assertTrue(f.calls.indexOf("release:17") < f.calls.indexOf("unregister"))
        assertTrue(f.calls.indexOf("unregister") < f.calls.indexOf("dispose"))
    }
    @Test fun interruptDoesNotWaitForCanvas() = runTest {
        val f = SharedMediaFixture(this)
        f.surface.readyGate = CompletableDeferred()
        f.port.load()
        val start = backgroundScope.async { runCatching { f.port.start(f.auth) } }
        runCurrent()
        f.port.interrupt(f.auth)
        assertTrue("cancel:17" in f.calls)
        assertTrue(start.await().isFailure)
        f.port.release(f.auth)
        assertTrue(f.surface.disposed)
    }
    @Test fun cancelBeforeTakeoverReturnsRetainsAndCancelsLateId() = runTest {
        val f = SharedMediaFixture(this)
        f.backend.takeoverGate = CompletableDeferred()
        f.port.load()
        val start = backgroundScope.async { runCatching { f.port.start(f.auth) } }
        runCurrent()
        f.port.interrupt(f.auth)
        assertFalse(start.isCompleted)
        f.backend.takeoverGate!!.complete(Unit)
        assertTrue(start.await().isFailure)
        f.port.release(f.auth)
        assertTrue("cancel:17" in f.calls && "release:17" in f.calls)
        assertFalse("create-surface" in f.calls)
    }
    @Test fun cancelDuringNativeStartStillRetiresAcceptedTarget() = runTest {
        val f = SharedMediaFixture(this)
        f.backend.startGate = CompletableDeferred()
        f.port.load()
        val start = backgroundScope.async { f.port.start(f.auth) }
        runCurrent()
        f.port.interrupt(f.auth)
        assertTrue("cancel:17" in f.calls)
        assertFalse(start.isCompleted)
        f.backend.startGate!!.complete(Unit)
        assertEquals(f.accepted, start.await())
        f.port.release(f.auth)
        assertTrue("media.stop" in f.calls)
        assertTrue(f.surface.disposed)
    }
    @Test fun callerCancellationKeepsApplicationOwner() = runTest {
        val f = SharedMediaFixture(this)
        f.backend.startGate = CompletableDeferred()
        f.port.load()
        val start = backgroundScope.async { f.port.start(f.auth) }
        runCurrent(); start.cancelAndJoin()
        f.port.interrupt(f.auth)
        f.backend.startGate!!.complete(Unit)
        f.port.release(f.auth)
        assertTrue("media.stop" in f.calls)
        assertTrue(f.surface.disposed)
    }
    @Test fun nativeReleaseBusyKeepsWindowAndPreventsReplacement() = runTest {
        val f = SharedMediaFixture(this); f.start()
        f.backend.releaseBusy = true
        assertFailsWith<IllegalStateException> { f.port.release(f.auth) }
        assertFalse(f.surface.disposed)
        assertFailsWith<IllegalStateException> { f.port.start(f.auth.copy(routeId = "other")) }
        f.backend.releaseBusy = false
        f.port.release(f.auth)
        assertTrue(f.surface.disposed)
        assertEquals(2, f.calls.count { it == "release:17" })
    }
    @Test fun stopFailureKeepsWindowUntilClosedAndUnregisterCanRetry() = runTest {
        val f = SharedMediaFixture(this); f.start()
        f.backend.stopBusy = true
        assertFailsWith<IllegalStateException> { f.port.release(f.auth) }
        assertFalse("unregister" in f.calls)
        f.backend.stopBusy = false; f.surface.unregisterBusy = true
        assertFailsWith<IllegalStateException> { f.port.release(f.auth) }
        assertFalse(f.surface.disposed)
        f.surface.unregisterBusy = false; f.port.release(f.auth)
        assertTrue(f.surface.disposed)
    }
    @Test fun controlsRequireCurrentTargetAndPresentedFrame() = runTest {
        val f = SharedMediaFixture(this); f.start()
        f.port.present(f.playing().copy(firstFrame = false))
        assertFailsWith<IllegalStateException> { f.port.setInputEnabled(f.target, true) }
        f.port.present(f.playing())
        assertFailsWith<IllegalStateException> { f.port.setFullscreen(f.target.copy(mediaId = 9u), true) }
        f.port.setInputEnabled(f.target, true)
        assertTrue(f.port.state.value.inputEnabled)
        f.port.setInputEnabled(f.target, false)
        assertFalse(f.port.state.value.inputEnabled)
        f.port.setFullscreen(f.target, true)
        assertTrue("input:false" in f.calls && "fullscreen:true" in f.calls)
        f.port.release(f.auth)
    }
    @Test fun detachWithoutAuthorizationDisconnectsPendingApproval() = runTest {
        val f = SharedMediaFixture(this); f.port.load()
        f.port.onUiDetached(null); runCurrent()
        assertTrue("disconnect" in f.calls)
    }
    @Test fun detachUsesApplicationOwnerAndRetriesBusyRelease() = runTest {
        val f = SharedMediaFixture(this); f.start(); f.backend.releaseBusy = true
        f.port.onUiDetached(f.auth); runCurrent()
        assertFalse(f.surface.disposed)
        assertFalse(f.port.state.value.clientAvailable)
        f.backend.releaseBusy = false
        advanceTimeBy(1_001); runCurrent()
        assertTrue(f.surface.disposed)
    }
    @Test fun hostUsesApprovedRouteWithoutCanvasOrManualInvitation() = runTest {
        val f = SharedMediaFixture(this); f.start(MediaRole.Host)
        assertFalse("create-surface" in f.calls)
        assertTrue("start:17:null" in f.calls)
        f.port.release(f.auth.copy(role = MediaRole.Host))
    }
}
