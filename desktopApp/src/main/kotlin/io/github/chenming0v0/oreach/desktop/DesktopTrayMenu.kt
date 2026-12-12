// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import java.awt.Font
import javax.swing.JMenuItem
import javax.swing.JPopupMenu
import javax.swing.UIManager

internal class DesktopTrayActions(
    val showWindow: () -> Unit,
    val openSettings: () -> Unit,
    val lockWorkstation: () -> Unit,
    val help: () -> Unit,
    val releases: () -> Unit,
    val exit: () -> Unit,
) {
    fun perform(command: DesktopTrayCommand) {
        when (command) {
            DesktopTrayCommand.SHOW_WINDOW -> showWindow()
            DesktopTrayCommand.OPEN_SETTINGS -> openSettings()
            DesktopTrayCommand.LOCK_WORKSTATION -> lockWorkstation()
            DesktopTrayCommand.HELP -> help()
            DesktopTrayCommand.RELEASES -> releases()
            DesktopTrayCommand.EXIT -> exit()
        }
    }
}

/** Swing 使用 Java2D 字体绘制文字，绕过 Windows AWT 原生菜单的逻辑字体重映射。 */
internal class DesktopTrayMenu(
    actions: DesktopTrayActions,
    private val isExiting: () -> Boolean,
    font: Font = desktopTrayMenuFont(),
) {
    init {
        if (UIManager.getLookAndFeel().javaClass.name != UIManager.getSystemLookAndFeelClassName()) {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName())
        }
    }

    val popup = JPopupMenu().apply { this.font = font }
    private val items = DesktopTrayCommand.entries.associateWith { command ->
        if (command == DesktopTrayCommand.LOCK_WORKSTATION || command == DesktopTrayCommand.EXIT) {
            popup.addSeparator()
        }
        JMenuItem(command.label).apply {
            this.font = font
            addActionListener { if (isEnabled && !isExiting()) actions.perform(command) }
            popup.add(this)
        }
    }

    init { update() }

    fun update(exiting: Boolean = isExiting()) {
        items.forEach { (command, item) ->
            item.isEnabled = !exiting
            item.text = if (exiting && command == DesktopTrayCommand.EXIT) TRAY_EXITING_LABEL else command.label
        }
    }
}
