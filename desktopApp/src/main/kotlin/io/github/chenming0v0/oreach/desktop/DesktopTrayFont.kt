// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import java.awt.Font
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.util.Locale

internal const val TRAY_EXITING_LABEL = "正在退出…"

internal enum class DesktopTrayCommand(val label: String) {
    SHOW_WINDOW("显示主界面"),
    OPEN_SETTINGS("打开设置"),
    LOCK_WORKSTATION("锁定本机"),
    HELP("帮助与反馈"),
    RELEASES("查看新版本"),
    EXIT("退出"),
}

private val logicalFontFamilies = setOf("dialog", "dialoginput", "sansserif", "serif", "monospaced")
private val preferredFontFamilies = listOf("Microsoft YaHei UI", "Microsoft YaHei", "SimSun")
private val trayMenuText = DesktopTrayCommand.entries.joinToString("") { it.label } + TRAY_EXITING_LABEL

internal fun desktopTrayMenuFont(
    systemFont: Font? = Toolkit.getDefaultToolkit().getDesktopProperty("win.menu.font") as? Font,
    installedFonts: List<Font> = GraphicsEnvironment.getLocalGraphicsEnvironment().allFonts.toList(),
): Font {
    val style = systemFont?.style ?: Font.PLAIN
    val size = systemFont?.size2D ?: 12f
    // 为 Swing 菜单选择覆盖全部文案的实体字体，保留系统字号及样式。
    // 不把 Java2D 的逻辑字体回退结果当作 Windows 原生菜单的字形保证。
    val candidates = sequence {
        if (systemFont != null) yield(Font(systemFont.name, style, 1))
        for (family in preferredFontFamilies) {
            yieldAll(installedFonts.filter { it.getFamily(Locale.ENGLISH).equals(family, ignoreCase = true) })
        }
        yieldAll(installedFonts)
    }
    return candidates
        .filter { it.getFamily(Locale.ENGLISH).lowercase(Locale.ROOT) !in logicalFontFamilies }
        .map { it.deriveFont(style, size) }
        .firstOrNull { it.canDisplayUpTo(trayMenuText) == -1 }
        ?: Font(Font.DIALOG, style, 1).deriveFont(size)
}
