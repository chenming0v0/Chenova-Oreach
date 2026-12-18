// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.assets

import androidx.compose.ui.text.font.FontFamily
import io.github.chenming0v0.oreach.ui.theme.OreachType
import io.github.chenming0v0.oreach.ui.theme.toMiuixTextStyles
import kotlin.test.Test
import kotlin.test.assertEquals

class PrototypeTypographyTest {
    @Test fun platformFamiliesReachEverySharedTextRole() {
        val type = OreachType(fontFamily = FontFamily.Serif, monospace = FontFamily.Cursive)
        for (style in listOf(type.display, type.title, type.headline, type.body, type.label, type.caption)) {
            assertEquals(FontFamily.Serif, style.fontFamily)
        }
        assertEquals(FontFamily.Cursive, type.mono.fontFamily)
        val miuix = type.toMiuixTextStyles()
        assertEquals(FontFamily.Serif, miuix.body1.fontFamily)
        assertEquals(FontFamily.Serif, miuix.title1.fontFamily)
    }

    @Test fun platformsWithoutOverridesKeepTheirNativeFallbacks() {
        val type = OreachType()
        assertEquals(FontFamily.SansSerif, type.fontFamily)
        assertEquals(FontFamily.Monospace, type.monospace)
    }
}
