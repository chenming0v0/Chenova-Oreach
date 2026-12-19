// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.Win32Exception
import com.sun.jna.platform.win32.WinReg
import java.awt.Color
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import javax.swing.BorderFactory
import javax.swing.JMenuItem
import javax.swing.JPopupMenu

internal const val TRAY_CORNER_DIAMETER = 18.0
private const val PERSONALIZE = "Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize"

internal enum class DesktopTrayTheme(
    val surface: Color,
    val text: Color,
    val hover: Color,
    val divider: Color,
    val disabled: Color,
) {
    LIGHT(Color(0xFAFAFA), Color(0x191919), Color(0xEAEAEA), Color(0xDDDDDD), Color(0x858585)),
    DARK(Color(0x202020), Color(0xFAFAFA), Color(0x383838), Color(0x414141), Color(0x969696)),
}

internal fun desktopTrayTheme(): DesktopTrayTheme {
    if (!System.getProperty("os.name").startsWith("Windows")) return DesktopTrayTheme.LIGHT
    val light = try {
        Advapi32Util.registryGetIntValue(WinReg.HKEY_CURRENT_USER, PERSONALIZE, "AppsUseLightTheme") != 0
    } catch (_: Win32Exception) {
        true
    }
    return if (light) DesktopTrayTheme.LIGHT else DesktopTrayTheme.DARK
}

/** 只定制托盘绘制，保留 Swing 菜单的键盘选择、焦点和命令分发。 */
internal class DesktopTrayMenuPopup(menuFont: Font) : JPopupMenu() {
    private var theme = DesktopTrayTheme.LIGHT

    init {
        font = menuFont
        isOpaque = false
        border = BorderFactory.createEmptyBorder(5, 5, 5, 5)
        applyTheme(desktopTrayTheme())
    }

    fun applyTheme(value: DesktopTrayTheme) {
        theme = value
        background = theme.surface
        foreground = theme.text
        repaint()
    }

    override fun paintComponent(g: Graphics) {
        val graphics = g as Graphics2D
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        val arc = TRAY_CORNER_DIAMETER.toInt()
        graphics.color = theme.surface
        graphics.fillRoundRect(0, 0, width, height, arc, arc)
        graphics.color = theme.divider
        graphics.drawRoundRect(0, 0, width - 1, height - 1, arc, arc)
    }

    fun addDivider() {
        add(object : Separator() {
            init { isOpaque = false }
            override fun getPreferredSize() = Dimension(1, 11)
            override fun getMaximumSize() = Dimension(Int.MAX_VALUE, preferredSize.height)
            override fun paintComponent(g: Graphics) {
                g.color = theme.divider
                g.fillRect(7, height / 2, width - 14, 1)
            }
        })
    }

    fun addCommand(label: String): JMenuItem = add(object : JMenuItem(label) {
        init {
            font = this@DesktopTrayMenuPopup.font
            isOpaque = false
            border = null
        }

        override fun getPreferredSize(): Dimension {
            val metrics = getFontMetrics(font)
            return Dimension(maxOf(116, metrics.stringWidth(text) + 32), maxOf(30, metrics.height + 10))
        }

        override fun paintComponent(g: Graphics) {
            val graphics = g as Graphics2D
            if (isEnabled && model.isArmed) {
                graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                graphics.color = theme.hover
                graphics.fillRoundRect(0, 0, width, height, 10, 10)
            }
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            graphics.color = if (isEnabled) theme.text else theme.disabled
            graphics.font = font
            val metrics = graphics.fontMetrics
            graphics.drawString(text, 14, (height - metrics.height) / 2 + metrics.ascent)
        }
    })
}
