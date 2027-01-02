// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
package io.github.chenming0v0.oreach.desktop

import androidx.compose.ui.text.font.FontFamily
import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopTypographyTest {
    // SystemFont 使用实例身份比较；描述中包含 family identity、各字重与样式，按值比较这些描述。
    @Test fun monospacePriorityDoesNotDependOnEnumerationOrder() {
        val installed = listOf("Consolas", "Cascadia Mono", "JetBrains Mono")
        assertEquals(FontFamily("JetBrains Mono").toString(), desktopMonospace(installed).toString())
        assertEquals(FontFamily("Cascadia Mono").toString(), desktopMonospace(installed.take(2)).toString())
    }

    @Test fun windowsUsesConsolasWhenOtherMonospaceFamiliesAreAbsent() {
        assertEquals(FontFamily("Consolas").toString(), desktopMonospace(listOf("Consolas")).toString())
    }

    @Test fun installedBodyFontsDoNotOverrideMonospaceFallback() {
        assertEquals(FontFamily.Monospace, desktopMonospace(listOf("MiSans", "Microsoft YaHei UI")))
        assertEquals(FontFamily.Monospace, desktopMonospace(emptyList()))
    }
}
