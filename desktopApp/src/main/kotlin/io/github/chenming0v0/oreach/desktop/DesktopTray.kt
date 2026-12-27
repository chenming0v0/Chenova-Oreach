// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.ApplicationScope
import com.sun.jna.Native
import com.sun.jna.platform.win32.User32
import java.awt.Desktop
import java.awt.SystemTray
import java.awt.TrayIcon
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PROJECT_URL = "https://github.com/chenming0v0/MoFo-Remote"

@Composable
internal fun ApplicationScope.DesktopTray(icon: Painter, lifecycle: DesktopWindowLifecycle) {
    val systemTray = remember { SystemTray.getSystemTray() }
    val image = remember(icon, systemTray) {
        val size = systemTray.trayIconSize
        icon.toAwtImage(Density(1f), LayoutDirection.Ltr, Size(size.width.toFloat(), size.height.toFloat()))
    }
    val tray = remember(lifecycle) {
        TrayIcon(image, "辰夕易达 · $DISPLAY_VERSION").apply {
            isImageAutoSize = true
            addActionListener { lifecycle.restoreWindow() }
        }
    }
    val scope = rememberCoroutineScope()
    fun perform(label: String, action: () -> Unit) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { action() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                tray.displayMessage("$label 失败", DesktopDiagnostics.message(error), TrayIcon.MessageType.ERROR)
            }
        }
    }
    val menu = remember(tray, lifecycle) {
        DesktopTrayMenu(
            actions = DesktopTrayActions(
                showWindow = lifecycle::restoreWindow,
                openSettings = lifecycle::openSettings,
                lockWorkstation = {
                    perform("锁定本机") {
                        check(User32.INSTANCE.LockWorkStation().booleanValue()) { "Windows 锁屏失败（错误 ${Native.getLastError()}）" }
                    }
                },
                help = { perform("打开帮助与反馈") { Desktop.getDesktop().browse(URI("$PROJECT_URL/issues")) } },
                releases = { perform("打开版本页面") { Desktop.getDesktop().browse(URI("$PROJECT_URL/releases")) } },
                exit = lifecycle::exit,
            ),
            isExiting = { lifecycle.exiting },
        )
    }
    val exiting = lifecycle.exiting
    SideEffect {
        if (tray.image !== image) tray.image = image
        menu.update(exiting)
    }
    DisposableEffect(tray, menu) {
        systemTray.add(tray)
        val popup = DesktopTrayPopup(tray, menu.popup, lifecycle::restoreWindow)
        onDispose {
            popup.close()
            systemTray.remove(tray)
        }
    }
}
