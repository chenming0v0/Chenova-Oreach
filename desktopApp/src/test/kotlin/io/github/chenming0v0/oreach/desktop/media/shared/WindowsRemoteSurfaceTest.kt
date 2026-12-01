// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import io.github.chenming0v0.oreach.ui.integration.UiRemoteSize
import io.github.chenming0v0.oreach.ui.session.RemoteSurfaceOptions
import io.github.chenming0v0.oreach.ui.session.TouchMode
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class WindowsRemoteSurfaceTest {
    private fun options(independent: Boolean) = RemoteSurfaceOptions(false, TouchMode.POINTER, false, false, false, independent)

    @Test fun authenticatedGeometryAndIndependentFocusReachTheSameSurface() = runTest {
        val f = SharedMediaFixture(this); f.backend.displaySize = 1920 to 1080
        f.start(); f.port.present(f.playing()); f.port.setInputEnabled(f.target, true)
        assertEquals(1920 to 1080, f.surface.size)
        assertEquals(UiRemoteSize(1920, 1080), f.port.remoteDisplay.value!!.size)
        assertEquals(f.auth, f.port.remoteDisplay.value!!.authorization)
        f.port.present(f.playing().copy(platform = f.port.state.value), options(true))
        assertTrue(f.surface.inputEnabled)
        f.port.present(f.playing().copy(platform = f.port.state.value), options(false))
        assertFalse(f.surface.inputEnabled); assertFalse(f.surface.disposed)
        assertTrue(f.port.state.value.inputEnabled)
        f.port.present(f.playing().copy(platform = f.port.state.value), options(true))
        assertTrue(f.surface.inputEnabled)
        assertEquals(1, f.calls.count { it == "create-surface" }); assertFalse("media.stop" in f.calls)
        f.port.release(f.auth); assertNull(f.port.remoteDisplay.value)
    }
    @Test fun absentGeometryDisablesNativePointerWithoutPreventingMediaStart() = runTest {
        val f = SharedMediaFixture(this); f.start(); f.port.present(f.playing())
        f.port.setInputEnabled(f.target, true)
        assertNull(f.surface.size); assertNull(f.port.remoteDisplay.value!!.size)
        assertFalse(f.port.remoteDisplay.value!!.input.relativePointer); assertFalse(f.surface.inputEnabled)
        assertFalse(f.surface.disposed); f.port.release(f.auth)
    }
    @Test fun closingGateDrainsBeforeRevokingSendAndSurvivesEffectCancellation() = runTest {
        val f = SharedMediaFixture(this); f.backend.displaySize = 1920 to 1080
        f.start(); f.port.present(f.playing()); f.port.setInputEnabled(f.target, true)
        val drained = CompletableDeferred<Unit>()
        f.surface.onInput = { enabled -> if (!enabled) {
            assertTrue(f.surface.active())
            drained.await()
        } }
        val closing = launch { f.port.present(f.playing().copy(viewOnly = true, platform = f.port.state.value), options(false)) }
        runCurrent(); closing.cancel(); drained.complete(Unit); closing.join()
        assertFalse(f.surface.active()); assertFalse(f.surface.inputEnabled); assertFalse(f.surface.disposed)
        assertFalse("media.stop" in f.calls)
        f.surface.onInput = {}; f.port.release(f.auth)
    }
}
