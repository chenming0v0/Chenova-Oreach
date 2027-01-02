// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopPlatformConfigurationTest {
    @Test fun usesWindowsComputerNameWithOreachPrefix() {
        assertEquals("oreach-HEI1491", DesktopPlatformConfiguration.defaultTailscaleHostname("HEI1491") { "ignored" })
    }

    @Test fun sanitizesSpecialCharactersAndFallsBackToHostName() {
        assertEquals("oreach-Work-PC-01", DesktopPlatformConfiguration.defaultTailscaleHostname(" Work PC (01) ") { "ignored" })
        assertEquals("oreach-MyDesktop", DesktopPlatformConfiguration.defaultTailscaleHostname("  ") { "MyDesktop.local" })
        assertEquals("oreach-windows", DesktopPlatformConfiguration.defaultTailscaleHostname(null) { null })
    }

    @Test fun respectsTailscaleSuffixBudget() {
        val longName = "A".repeat(80)
        val result = DesktopPlatformConfiguration.defaultTailscaleHostname(longName) { null }
        assertEquals(58, result.length)
        assertEquals("oreach-" + "A".repeat(51), result)
    }
}
