// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.app

import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.rememberWindowState
import io.github.chenming0v0.oreach.desktop.media.client.DesktopMediaFullscreen
import io.github.chenming0v0.oreach.resources.Res
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme

@Composable
internal fun MediaWindow(controller: MediaSessionController, configurationError: String?, onClosed: () -> Unit) {
    val scope = rememberCoroutineScope()
    Window(title = "辰夕易达 · 远程画面", state = rememberWindowState(width = 1440.dp, height = 900.dp),
        icon = painterResource(Res.drawable.oreach_logo_brand),
        onCloseRequest = {
            scope.launch { try { controller.stop(); onClosed() } catch (e: Exception) { controller.fail(e) } }
        }) {
        val fullscreen = remember(window) { DesktopMediaFullscreen(window) }
        var full by remember { mutableStateOf(false) }
        MiuixTheme(colors = darkColorScheme()) {
            MediaPanel(controller, configurationError) {
                try { full = !full; fullscreen.setEnabled(full) } catch (e: Exception) { controller.fail(e) }
            }
        }
    }
}
