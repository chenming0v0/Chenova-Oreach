// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import java.awt.Dimension
import java.awt.Point
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopTrayPopupTest {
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
