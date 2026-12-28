// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.privileges

import io.github.chenming0v0.oreach.android.media.host.input.HostInputKind
import org.junit.Assert.assertEquals
import org.junit.Test

class PrivilegeSelectionTest {
    @Test fun ordinaryModeNeverUsesRootOrShizuku() {
        assertEquals(HostInputKind.ACCESSIBILITY, PrivilegeChoice.ACCESSIBILITY.input(true, true, true))
        assertEquals(HostInputKind.VIEW_ONLY, PrivilegeChoice.ACCESSIBILITY.input(true, true, false))
    }

    @Test fun privilegedInputWorksWithoutAccessibility() {
        assertEquals(HostInputKind.ROOT, PrivilegeChoice.ROOT.input(true, false, false))
        assertEquals(HostInputKind.SHIZUKU, PrivilegeChoice.SHIZUKU.input(false, true, false))
    }

    @Test fun selectedUnavailableBackendDoesNotSilentlyChangePrivilege() {
        assertEquals(HostInputKind.VIEW_ONLY, PrivilegeChoice.ROOT.input(false, true, true))
        assertEquals(HostInputKind.VIEW_ONLY, PrivilegeChoice.SHIZUKU.input(true, false, true))
    }

    @Test fun removedChoiceRequiresAccessibilityEvenWithPrivilegedServicesReady() {
        val choice = PrivilegeChoice.fromId("removed_backend")
        assertEquals("accessibility", choice.id)
        assertEquals(HostInputKind.VIEW_ONLY, choice.input(true, true, false))
        assertEquals(HostInputKind.ACCESSIBILITY, choice.input(true, true, true))
    }

    @Test fun persistedChoicesRoundTripAndDefaultToOrdinaryMode() {
        assertEquals(setOf("root", "shizuku", "accessibility"), PrivilegeChoice.entries.map { it.id }.toSet())
        PrivilegeChoice.entries.forEach { assertEquals(it, PrivilegeChoice.fromId(it.id)) }
        assertEquals(PrivilegeChoice.ACCESSIBILITY, PrivilegeChoice.fromId(null))
    }
}
