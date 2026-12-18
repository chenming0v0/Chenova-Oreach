// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
package io.github.chenming0v0.oreach.desktop

import androidx.compose.ui.text.font.FontFamily
import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopTypographyTest {
    // SystemFont 使用实例身份比较；描述中包含 family identity、各字重与样式，按值比较这些描述。
    @Test fun prototypeFontPriorityDoesNotDependOnEnumerationOrder() {
        val type = desktopPrototypeTypography(listOf("Microsoft YaHei UI", "MiSans", "Consolas", "Cascadia Mono"))
        assertEquals(FontFamily("MiSans").toString(), type.fontFamily.toString())
        assertEquals(FontFamily("Cascadia Mono").toString(), type.monospace.toString())
    }

    @Test fun windowsUsesInstalledChineseAndMonospaceFamilies() {
        val type = desktopPrototypeTypography(listOf("Microsoft YaHei", "Microsoft YaHei UI", "Consolas"))
        assertEquals(FontFamily("Microsoft YaHei UI").toString(), type.fontFamily.toString())
        assertEquals(FontFamily("Consolas").toString(), type.monospace.toString())
    }

    @Test fun unknownFamiliesDoNotSelectANonexistentFont() {
        val type = desktopPrototypeTypography(listOf("Unrelated Font"))
        assertEquals(FontFamily.SansSerif, type.fontFamily)
        assertEquals(FontFamily.Monospace, type.monospace)
    }
}
