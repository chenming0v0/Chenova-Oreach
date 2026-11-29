// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.chenova.oreach.MoFoApp
import dev.chenova.oreach.desktop.engine.DesktopHostBridge
import dev.chenova.oreach.desktop.engine.DesktopEngineBridge
import dev.chenova.oreach.desktop.engine.DesktopStreamingBridge
import dev.chenova.oreach.desktop.engine.EngineLoader
import dev.chenova.oreach.desktop.tray.DesktopTray

fun main() = application {
    val windowState = rememberWindowState(
        size = DpSize(1100.dp, 720.dp),
        position = WindowPosition.Aligned(Alignment.Center),
    )
    // 进程内只探测一次；dll 缺失不崩溃，界面顶部出提示条
    val engineReady = remember { EngineLoader.isEngineAvailable() }
    val engine = remember { DesktopEngineBridge() }
    val streaming = remember { DesktopStreamingBridge() }
    val host = remember { DesktopHostBridge() }

    Window(
        onCloseRequest = ::exitApplication,
        state = windowState,
        title = "MoFo Remote",
    ) {
        Column(Modifier.fillMaxSize()) {
            if (!engineReady) {
                EngineBanner(Modifier.fillMaxWidth())
            }
            MoFoApp(
                engine = engine,
                streaming = streaming,
                host = host,
            )
        }
    }

    DesktopTray(
        onShowWindow = { windowState.isMinimized = false },
        onExit = ::exitApplication,
    )
}
