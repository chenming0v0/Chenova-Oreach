// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.remotemount

import io.github.chenming0v0.oreach.ui.integration.UiRemotePresentation
import io.github.chenming0v0.oreach.ui.integration.withPresentation
import io.github.chenming0v0.oreach.ui.session.*
import kotlin.test.*

class RemotePipPresentationTest {
    private val options = RemoteSurfaceOptions(true, TouchMode.POINTER, false, true, true,
        independentPointerEnabled = true, pointerCaptureRequested = true, keyboardBottomInsetPx = 320)

    @Test fun pipAndEntrySuspendAllInputWithoutChangingWatchOrFullscreenPreference() {
        for (watch in listOf(false, true)) {
            val original = RemoteRuntimeState(active = true, watchOnly = watch, fullscreen = true, volumePercent = 43)
            for (presentation in listOf(UiRemotePresentation(inputSuspended = true),
                UiRemotePresentation(pictureInPicture = true, inputSuspended = true))) {
                val projected = presentation.withPresentation(original)
                assertEquals(watch, projected.watchOnly)
                assertTrue(projected.fullscreen)
                assertEquals(43, projected.volumePercent)
                assertFalse(projected.ended)
                val suspended = options.forPresentation(projected)
                assertFalse(suspended.nativePointerEnabled)
                assertFalse(suspended.independentPointerEnabled)
                assertFalse(suspended.pointerCaptureRequested)
                assertFalse(suspended.rightButtonMode)
                assertFalse(suspended.pinchZoom)
                assertEquals(0, suspended.keyboardBottomInsetPx)
                assertEquals(options.touchMode, suspended.touchMode)
                assertSame(options, options.forPresentation(UiRemotePresentation().withPresentation(original)))
            }
        }
    }
    @Test fun activePipRemainsNonInteractiveEvenWithoutFocusSuspensionProjection() {
        assertFalse(options.forPresentation(RemoteRuntimeState(pictureInPicture = true)).nativePointerEnabled)
        assertFalse(UiRemotePresentation().withPresentation(RemoteRuntimeState()).pictureInPicture)
        assertNull(UiRemotePresentation().enterPip)
    }
}
