// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import java.awt.Font
import java.awt.GraphicsEnvironment
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class DesktopTrayFontTest {
    private val text = "显示主界面打开设置锁定本机帮助与反馈查看新版本退出正在退出…"
    private val installedFonts = GraphicsEnvironment.getLocalGraphicsEnvironment().allFonts.toList()

    @Test fun selectedPhysicalFontCoversEveryMenuLabelAndExitState() {
        val font = desktopTrayMenuFont()
        assertEquals(-1, font.canDisplayUpTo(text), "菜单字体缺少中文字形：$font")
        assertFalse(font.getFamily(Locale.ENGLISH) in listOf("Dialog", "DialogInput", "SansSerif", "Serif", "Monospaced"))
    }

    @Test fun westernSystemMenuFallsBackToChineseFontWithoutChangingItsSize() {
        val western = Font("Arial", Font.PLAIN, 15)
        val font = desktopTrayMenuFont(western, installedFonts)
        assertEquals(-1, font.canDisplayUpTo(text))
        assertEquals(western.size2D, font.size2D)
        assertEquals(western.style, font.style)
    }

    @Test fun chineseSystemMenuKeepsItsFaceAndFractionalSize() {
        val chinese = installedFonts.first { it.getFamily(Locale.ENGLISH) == "Microsoft YaHei UI" }
            .deriveFont(Font.PLAIN, 13.5f)
        val font = desktopTrayMenuFont(chinese, installedFonts)
        assertEquals(chinese.getFamily(Locale.ENGLISH), font.getFamily(Locale.ENGLISH))
        assertEquals(chinese.size2D, font.size2D)
    }

    @Test fun logicalSystemFontIsReplacedEvenWhenJava2dCanRenderChinese() {
        val logical = Font(Font.DIALOG, Font.PLAIN, 12)
        val font = desktopTrayMenuFont(logical, installedFonts)
        assertFalse(font.getFamily(Locale.ENGLISH) == Font.DIALOG)
        assertEquals(-1, font.canDisplayUpTo(text))
    }
}
