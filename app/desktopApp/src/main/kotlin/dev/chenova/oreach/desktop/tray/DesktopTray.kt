// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.desktop.tray

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.rememberTrayState

/** 托盘骨架：显示主窗口 / 退出。被控端后台常驻语义留给 M2。 */
@Composable
fun ApplicationScope.DesktopTray(
    onShowWindow: () -> Unit,
    onExit: () -> Unit,
) {
    val trayState = rememberTrayState()
    Tray(
        icon = ColorPainter(Color(0xFF3482FF)),
        state = trayState,
        tooltip = "MoFo Remote",
        onAction = onShowWindow,
    ) {
        Item("显示主窗口", onClick = onShowWindow)
        Item("退出", onClick = onExit)
    }
}
