// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.privileges

import io.github.chenming0v0.oreach.android.media.host.input.HostInputKind
import org.junit.Assert.*
import org.junit.Test

class PrivilegeSelectionTest {
    @Test fun ordinaryModeNeverUsesRootOrShizuku() {
        assertEquals(HostInputKind.ACCESSIBILITY, PrivilegeChoice.ACCESSIBILITY.input(true, true, true, true))
        assertEquals(HostInputKind.VIEW_ONLY, PrivilegeChoice.ACCESSIBILITY.input(true, true, true, false))
    }
    @Test fun privilegedInputWorksWithoutAccessibility() {
        assertEquals(HostInputKind.ROOT, PrivilegeChoice.ROOT.input(true, false, false, false))
        assertEquals(HostInputKind.SHIZUKU, PrivilegeChoice.SHIZUKU.input(false, true, false, false))
    }
    @Test fun selectedUnavailableBackendDoesNotSilentlyChangePrivilege() {
        assertEquals(HostInputKind.VIEW_ONLY, PrivilegeChoice.ROOT.input(false, true, true, true))
        assertEquals(HostInputKind.VIEW_ONLY, PrivilegeChoice.SHIZUKU.input(true, false, true, true))
    }
    @Test fun deviceOwnerStillNeedsARealAccessibilityService() {
        assertEquals(HostInputKind.VIEW_ONLY, PrivilegeChoice.DHIZUKU.input(true, true, true, false))
        assertEquals(HostInputKind.VIEW_ONLY, PrivilegeChoice.DHIZUKU.input(true, true, false, true))
        assertEquals(HostInputKind.ACCESSIBILITY, PrivilegeChoice.DHIZUKU.input(true, true, true, true))
    }
    @Test fun persistedChoicesRoundTripAndUnknownChoiceUsesOrdinaryMode() {
        PrivilegeChoice.entries.forEach { assertEquals(it, PrivilegeChoice.fromId(it.id)) }
        assertEquals(PrivilegeChoice.ACCESSIBILITY, PrivilegeChoice.fromId(null))
        assertEquals(PrivilegeChoice.ACCESSIBILITY, PrivilegeChoice.fromId("removed_backend"))
    }
}
