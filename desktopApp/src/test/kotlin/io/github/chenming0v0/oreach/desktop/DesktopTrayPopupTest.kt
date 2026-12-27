// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import java.awt.Dimension
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.MouseEvent
import javax.swing.JPanel
import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopTrayPopupTest {
    @Test fun leftClickRestoresAndReactivatesWhileRightClickOnlyOpensMenu() {
        val lifecycle = DesktopWindowLifecycle(trayAvailable = true) { error("点击托盘不应退出") }
        var menus = 0
        val listener = DesktopTrayMouseListener(lifecycle::restoreWindow) { menus++ }
        val source = JPanel()
        fun click(button: Int, count: Int = 1) = MouseEvent(
            source, MouseEvent.MOUSE_CLICKED, 0, 0, 0, 0, count, false, button,
        )
        lifecycle.closeWindow()
        listener.mouseReleased(MouseEvent(source, MouseEvent.MOUSE_RELEASED, 0, 0, 0, 0, 1, true, MouseEvent.BUTTON3))
        listener.mouseClicked(click(MouseEvent.BUTTON3))
        listener.mouseClicked(click(MouseEvent.BUTTON2))
        assertEquals(1, menus)
        assertEquals(false, lifecycle.visible)
        listener.mouseClicked(click(MouseEvent.BUTTON1))
        assertEquals(true, lifecycle.visible)
        assertEquals(1, lifecycle.activationRequest)
        listener.mouseClicked(click(MouseEvent.BUTTON1))
        assertEquals(2, lifecycle.activationRequest)
        assertEquals(1, menus)
    }

    @Test fun bottomRightTrayMenuStaysAboveTaskbarAndInsideWorkArea() {
        assertEquals(Point(1730, 800), desktopTrayPopupLocation(
            Point(1910, 1060), Dimension(190, 240), Rectangle(0, 0, 1920, 1040)))
    }

    @Test fun leftMonitorWithNegativeCoordinatesUsesItsOwnWorkArea() {
        assertEquals(Point(-1900, 800), desktopTrayPopupLocation(
            Point(-1900, 1060), Dimension(190, 240), Rectangle(-1920, 0, 1920, 1040)))
    }

    @Test fun topOrLeftTaskbarClampsToTheStartOfWorkArea() {
        assertEquals(Point(48, 40), desktopTrayPopupLocation(
            Point(10, 10), Dimension(190, 240), Rectangle(48, 40, 1872, 1040)))
    }
}
