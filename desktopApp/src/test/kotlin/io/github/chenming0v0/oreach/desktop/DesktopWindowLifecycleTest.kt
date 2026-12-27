// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopWindowLifecycleTest {
    @Test fun closingToTrayKeepsTheApplicationAliveAndCanBeRepeated() {
        var shutdowns = 0
        val lifecycle = DesktopWindowLifecycle(trayAvailable = true) { shutdowns++ }
        repeat(3) { attempt ->
            lifecycle.closeWindow()
            assertFalse(lifecycle.visible)
            assertFalse(lifecycle.exiting)
            assertEquals(0, shutdowns)
            lifecycle.restoreWindow()
            assertTrue(lifecycle.visible)
            assertEquals(attempt + 1, lifecycle.activationRequest)
        }
    }

    @Test fun settingsRestoresTheWindowAndEachRequestCanNavigateAgain() {
        val lifecycle = DesktopWindowLifecycle(trayAvailable = true) { error("设置不应触发退出") }
        lifecycle.closeWindow()
        lifecycle.openSettings()
        assertTrue(lifecycle.visible)
        assertEquals(1, lifecycle.settingsRequest)
        assertEquals(1, lifecycle.activationRequest)
        lifecycle.openSettings()
        assertEquals(2, lifecycle.settingsRequest)
        assertEquals(2, lifecycle.activationRequest)
    }

    @Test fun trayExitStartsCleanupOnlyOnceAndIgnoresLaterActions() {
        var shutdowns = 0
        val lifecycle = DesktopWindowLifecycle(trayAvailable = true) { shutdowns++ }
        lifecycle.closeWindow()
        lifecycle.exit()
        lifecycle.exit()
        lifecycle.restoreWindow()
        lifecycle.openSettings()
        lifecycle.closeWindow()
        assertTrue(lifecycle.exiting)
        assertFalse(lifecycle.visible)
        assertEquals(1, shutdowns)
        assertEquals(0, lifecycle.activationRequest)
        assertEquals(0, lifecycle.settingsRequest)
    }

    @Test fun closingWithoutTrayExitsInsteadOfHidingAnUnreachableWindow() {
        var shutdowns = 0
        val lifecycle = DesktopWindowLifecycle(trayAvailable = false) { shutdowns++ }
        lifecycle.closeWindow()
        lifecycle.closeWindow()
        assertTrue(lifecycle.visible)
        assertTrue(lifecycle.exiting)
        assertEquals(1, shutdowns)
    }

    @Test fun explicitExitAlsoWorksWhileTheMainWindowIsVisible() {
        var shutdowns = 0
        val lifecycle = DesktopWindowLifecycle(trayAvailable = true) { shutdowns++ }
        lifecycle.exit()
        assertTrue(lifecycle.visible)
        assertTrue(lifecycle.exiting)
        assertEquals(1, shutdowns)
    }
}
