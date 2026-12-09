// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.rememberTrayState
import com.sun.jna.Native
import com.sun.jna.platform.win32.User32
import java.awt.Desktop
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PROJECT_URL = "https://github.com/chenming0v0/MoFo-Remote"

@Composable
internal fun ApplicationScope.DesktopTray(icon: Painter, lifecycle: DesktopWindowLifecycle) {
    val trayState = rememberTrayState()
    val scope = rememberCoroutineScope()
    val enabled = !lifecycle.exiting
    fun perform(label: String, action: () -> Unit) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { action() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                trayState.sendNotification(Notification("$label 失败", DesktopDiagnostics.message(error), Notification.Type.Error))
            }
        }
    }
    Tray(icon = icon, state = trayState, tooltip = "辰夕易达 · $DISPLAY_VERSION", onAction = lifecycle::restoreWindow) {
        Item("显示主界面", enabled = enabled, onClick = lifecycle::restoreWindow)
        Item("打开设置", enabled = enabled, onClick = lifecycle::openSettings)
        Separator()
        Item("锁定本机", enabled = enabled, onClick = {
            perform("锁定本机") {
                check(User32.INSTANCE.LockWorkStation().booleanValue()) { "Windows 锁屏失败（错误 ${Native.getLastError()}）" }
            }
        })
        Item("帮助与反馈", enabled = enabled, onClick = {
            perform("打开帮助与反馈") { Desktop.getDesktop().browse(URI("$PROJECT_URL/issues")) }
        })
        Item("查看新版本", enabled = enabled, onClick = {
            perform("打开版本页面") { Desktop.getDesktop().browse(URI("$PROJECT_URL/releases")) }
        })
        Separator()
        Item(if (lifecycle.exiting) "正在退出…" else "退出", enabled = enabled, onClick = lifecycle::exit)
    }
}
