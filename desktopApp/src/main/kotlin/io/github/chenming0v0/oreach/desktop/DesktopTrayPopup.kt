// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import java.awt.Dimension
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.TrayIcon
import java.awt.Window
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.JDialog
import javax.swing.JPopupMenu
import javax.swing.event.PopupMenuEvent
import javax.swing.event.PopupMenuListener

/** 用可聚焦的微型宿主接入 Swing 菜单，支持主窗口隐藏时的键盘导航及失焦关闭。 */
internal class DesktopTrayPopup(private val tray: TrayIcon, private val popup: JPopupMenu) : AutoCloseable {
    private var owner: JDialog? = null
    private val listener = object : MouseAdapter() {
        override fun mousePressed(event: MouseEvent) = maybeShow(event)
        override fun mouseReleased(event: MouseEvent) = maybeShow(event)
    }
    private val popupListener = object : PopupMenuListener {
        override fun popupMenuWillBecomeVisible(event: PopupMenuEvent) = Unit
        override fun popupMenuWillBecomeInvisible(event: PopupMenuEvent) { owner?.isVisible = false }
        override fun popupMenuCanceled(event: PopupMenuEvent) { owner?.isVisible = false }
    }

    init {
        tray.addMouseListener(listener)
        popup.addPopupMenuListener(popupListener)
    }

    private fun maybeShow(event: MouseEvent) {
        if (!event.isPopupTrigger || popup.isVisible) return
        // Windows 托盘事件坐标是物理像素；PointerInfo 与 Swing 工作区使用一致的 DPI 坐标。
        val pointer = MouseInfo.getPointerInfo() ?: return
        val point = pointer.location
        val configuration = pointer.device.defaultConfiguration
        val insets = Toolkit.getDefaultToolkit().getScreenInsets(configuration)
        val bounds = Rectangle(configuration.bounds).apply {
            x += insets.left
            y += insets.top
            width -= insets.left + insets.right
            height -= insets.top + insets.bottom
        }
        val location = desktopTrayPopupLocation(point, popup.preferredSize, bounds)
        val window = owner ?: JDialog(null as java.awt.Frame?).apply {
            isUndecorated = true
            type = Window.Type.POPUP
            isAlwaysOnTop = true
            setSize(1, 1)
            addWindowFocusListener(object : WindowAdapter() {
                override fun windowLostFocus(event: WindowEvent) { popup.isVisible = false }
            })
        }.also { owner = it }
        window.location = location
        window.isVisible = true
        window.toFront()
        popup.show(window.contentPane, 0, 0)
        window.requestFocus()
    }

    override fun close() {
        tray.removeMouseListener(listener)
        popup.isVisible = false
        popup.removePopupMenuListener(popupListener)
        owner?.dispose()
        owner = null
    }
}

internal fun desktopTrayPopupLocation(anchor: Point, size: Dimension, workArea: Rectangle): Point = Point(
    anchor.x.coerceIn(workArea.x, maxOf(workArea.x, workArea.x + workArea.width - size.width)),
    anchor.y.coerceIn(workArea.y, maxOf(workArea.y, workArea.y + workArea.height - size.height)),
)
