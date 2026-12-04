// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.desktop.media.app.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
        assertTrue(f.port.state.value.volumeAvailable)
        assertEquals(0, f.port.state.value.volume)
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
    @Test fun clientStereoNegotiatesAndVolumeZeroReachesTheAuthorizedNativeSink() = runTest {
        val f = SharedMediaFixture(this); f.start()
        assertTrue("\"audio\":\"stereo\"" in f.backend.startedOptions)
        f.port.present(f.playing())
        assertTrue(f.port.state.value.volumeAvailable)
        f.port.setVolume(f.target, 0)
        assertEquals(listOf(f.target to 0), f.backend.volumeCalls)
        assertEquals(0, f.port.state.value.volume)
        assertFailsWith<IllegalStateException> { f.port.setVolume(f.target.copy(generation = 2u), 50) }
        f.port.release(f.auth)
        assertEquals(0, f.port.state.value.volume)
    }
    @Test fun clientMutesWhenTheTrustedHostOfferHasNoStereoCapture() = runTest {
        val f = SharedMediaFixture(this)
        f.backend.stereoCapture = false
        f.start()
        assertTrue("\"audio\":\"muted\"" in f.backend.startedOptions)
        assertFalse(f.port.state.value.volumeAvailable)
        f.port.release(f.auth)
    }
    @Test fun clientMutesWhenLocalPlaybackIsUnavailable() = runTest {
        val f = SharedMediaFixture(this)
        f.backend.playback = false
        f.start()
        assertTrue("\"audio\":\"muted\"" in f.backend.startedOptions)
        assertFalse(f.port.state.value.volumeAvailable)
        assertEquals(0, f.port.state.value.volume)
        f.port.release(f.auth)
    }
    @Test fun hostSelectsVirtualDisplayAndUsesHelperReturnedDisplayId() = runTest {
        val f = SharedMediaFixture(this)
        val port = WindowsMediaPlatformPort(f.backend, SharedSurfaceFactory { _, _, _, _, _ -> error("host must not create a client surface") },
            backgroundScope, StandardTestDispatcher(testScheduler), hostDisplayChooser = { choices -> choices.single { it.virtual } })
        port.load(); port.start(f.auth.copy(role = MediaRole.Host))
        assertTrue("virtual-display:17:1280:720:30" in f.calls)
        assertEquals(f.backend.virtualDisplayId, jsonObject(f.backend.startedOptions).getValue("display_id").jsonPrimitive.content)
        port.release(f.auth.copy(role = MediaRole.Host))
    }
    @Test fun hostExplicitlySelectsPhysicalDisplayWithoutCreatingHelper() = runTest {
        val f = SharedMediaFixture(this)
        val port = WindowsMediaPlatformPort(f.backend, SharedSurfaceFactory { _, _, _, _, _ -> error("host must not create a client surface") },
            backgroundScope, StandardTestDispatcher(testScheduler), hostDisplayChooser = { choices -> choices.single { it.displayId == "real-display" } })
        port.load(); port.start(f.auth.copy(role = MediaRole.Host))
        assertFalse(f.calls.any { it.startsWith("virtual-display:") })
        assertTrue(f.backend.startedOptions.contains("real-display"))
        port.release(f.auth.copy(role = MediaRole.Host))
    }

    @Test fun hostListsPhysicalDisplayBeforeExistingVirtualDisplayAndCreationOption() = runTest {
        val f = SharedMediaFixture(this)
        var choices: List<HostDisplayChoice>? = null
        val port = WindowsMediaPlatformPort(f.backend, SharedSurfaceFactory { _, _, _, _, _ -> error("host must not create a client surface") },
            backgroundScope, StandardTestDispatcher(testScheduler), hostDisplayChooser = { available ->
                choices = available
                available.first()
            })
        port.load(); port.start(f.auth.copy(role = MediaRole.Host))
        assertEquals(listOf("real-display", "virtual-display", "virtual"), choices!!.map { it.displayId })
        assertFalse(choices!![0].virtual)
        assertTrue(choices!![1].installedVirtual)
        assertFalse(choices!![1].virtual)
        assertTrue(choices!![1].label.startsWith("已安装虚拟显示器"))
        assertTrue(choices!![2].label.startsWith("创建受控虚拟副屏"))
        assertTrue(f.backend.startedOptions.contains("real-display"))
        port.release(f.auth.copy(role = MediaRole.Host))
    }

    @Test fun hostUsesOnlyAvailableDisplayWithoutShowingChooser() = runTest {
        val f = SharedMediaFixture(this)
        f.backend.displaysJson = """[{"display_id":"virtual-display","name":"Virtual Display Driver","virtual_display":false}]"""
        val port = WindowsMediaPlatformPort(f.backend, SharedSurfaceFactory { _, _, _, _, _ -> error("host must not create a client surface") },
            backgroundScope, StandardTestDispatcher(testScheduler), hostDisplayChooser = { error("single display must not prompt") })
        port.load(); port.start(f.auth.copy(role = MediaRole.Host))
        assertTrue(f.backend.startedOptions.contains("virtual-display"))
        assertFalse(f.calls.any { it.startsWith("virtual-display:") })
        port.release(f.auth.copy(role = MediaRole.Host))
    }
    @Test fun hostUsesApprovedRouteWithoutCanvasOrManualInvitation() = runTest {
        val f = SharedMediaFixture(this); f.start(MediaRole.Host)
        assertFalse("create-surface" in f.calls)
        assertTrue("start:17:null" in f.calls)
        f.port.release(f.auth.copy(role = MediaRole.Host))
    }
}
