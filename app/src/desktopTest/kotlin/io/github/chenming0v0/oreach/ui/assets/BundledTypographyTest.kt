// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
package io.github.chenming0v0.oreach.ui.assets

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.text.font.FontFamily
import io.github.chenming0v0.oreach.resources.Res
import io.github.chenming0v0.oreach.resources.noto_sans_sc_ui
import io.github.chenming0v0.oreach.ui.theme.LocalOreachType
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.theme.OreachType
import io.github.chenming0v0.oreach.ui.theme.rememberOreachType
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.resources.Font
import org.junit.Test
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.awt.Font as AwtFont
import kotlin.test.assertEquals
import kotlin.test.assertSame

class BundledTypographyTest {
    private val label = "搜索设备 · 澄澈书房 PC-2048"

    @Test fun sharedThemeUsesThePackagedFontWithoutAnOverride() = runDesktopComposeUiTest(width = 320, height = 80) {
        setContent {
            val expected = FontFamily(Font(Res.font.noto_sans_sc_ui))
            OreachTheme(popupHost = false) {
                val type = OreachTheme.type
                assertEquals(expected, type.fontFamily)
                assertEquals(expected, type.body.fontFamily)
                assertEquals(expected, MiuixTheme.textStyles.title1.fontFamily)
                assertEquals(expected, MiuixTheme.textStyles.body1.fontFamily)
                assertEquals(FontFamily.Monospace, type.mono.fontFamily)
                BasicText(label, style = type.body)
            }
        }
        onNodeWithText(label).assertIsDisplayed()
    }

    @Test fun desktopMonospaceAndExplicitOverridesStayIndependent() = runDesktopComposeUiTest(width = 320, height = 80) {
        val custom = OreachType(fontFamily = FontFamily.Serif, monospace = FontFamily.Cursive)
        setContent {
            val desktop = rememberOreachType(monospace = custom.monospace)
            assertEquals(FontFamily(Font(Res.font.noto_sans_sc_ui)), desktop.body.fontFamily)
            assertEquals(custom.monospace, desktop.mono.fontFamily)
            CompositionLocalProvider(LocalOreachType provides custom) {
                OreachTheme(dark = false, popupHost = false) {
                    assertSame(custom, OreachTheme.type)
                    assertEquals(custom.fontFamily, MiuixTheme.textStyles.body1.fontFamily)
                    BasicText("PC-2048", style = OreachTheme.type.body)
                }
            }
        }
        onNodeWithText("PC-2048").assertIsDisplayed()
    }

    @Test fun packagedFontCoversChineseDeviceNamesWithoutSystemFallback() = runTest {
        // 直接读取物理字库，避免系统字体补字掩盖打包错误。无需安装字体或创建窗口。
        val face = Res.readBytes("font/noto_sans_sc_ui.ttf").inputStream().use { AwtFont.createFont(AwtFont.TRUETYPE_FONT, it) }
        assertEquals(-1, face.canDisplayUpTo(label))
    }
}
