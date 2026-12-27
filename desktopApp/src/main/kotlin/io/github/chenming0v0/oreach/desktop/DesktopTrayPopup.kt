// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import java.awt.Dimension
import java.awt.GraphicsDevice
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
import java.awt.geom.RoundRectangle2D
import javax.swing.JDialog
import javax.swing.event.PopupMenuEvent
import javax.swing.event.PopupMenuListener

internal class DesktopTrayMouseListener(
    private val restoreWindow: () -> Unit,
    private val showMenu: () -> Unit,
) : MouseAdapter() {
    override fun mouseClicked(event: MouseEvent) {
        if (event.button == MouseEvent.BUTTON1 && event.clickCount == 1) restoreWindow()
    }

    override fun mousePressed(event: MouseEvent) {
        if (event.isPopupTrigger) showMenu()
    }

    override fun mouseReleased(event: MouseEvent) {
        if (event.isPopupTrigger) showMenu()
    }
}

/** 使用与菜单等大的宿主，保留 Swing 键盘导航和失焦关闭。 */
internal class DesktopTrayPopup(
    private val tray: TrayIcon,
    private val popup: DesktopTrayMenuPopup,
    restoreWindow: () -> Unit,
) : AutoCloseable {
    private var owner: JDialog? = null
    private val listener = DesktopTrayMouseListener(
        restoreWindow = {
            popup.isVisible = false
            restoreWindow()
        },
        showMenu = ::showMenu,
    )
    private val popupListener = object : PopupMenuListener {
        override fun popupMenuWillBecomeVisible(event: PopupMenuEvent) = Unit
        override fun popupMenuWillBecomeInvisible(event: PopupMenuEvent) { owner?.isVisible = false }
        override fun popupMenuCanceled(event: PopupMenuEvent) { owner?.isVisible = false }
    }

    init {
        tray.addMouseListener(listener)
        popup.addPopupMenuListener(popupListener)
    }

    private fun showMenu() {
        if (popup.isVisible) return
        popup.applyTheme(desktopTrayTheme())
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
            rootPane.border = null
            addWindowFocusListener(object : WindowAdapter() {
                override fun windowLostFocus(event: WindowEvent) { popup.isVisible = false }
            })
        }.also { owner = it }
        window.contentPane.background = popup.background
        window.bounds = Rectangle(location, popup.preferredSize)
        if (pointer.device.isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSPARENT)) {
            window.shape = RoundRectangle2D.Double(0.0, 0.0, window.width.toDouble(), window.height.toDouble(),
                TRAY_CORNER_DIAMETER, TRAY_CORNER_DIAMETER)
        }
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
