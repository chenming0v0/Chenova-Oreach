// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import androidx.compose.runtime.*
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import io.github.chenming0v0.oreach.ui.integration.*

@Composable
internal fun rememberWindowsRemotePlatform(port: WindowsMediaPlatformPort, window: WindowState): UiRemotePlatform = remember(port, window) {
    UiRemotePlatform(
        content = { shared, modifier, options -> WindowsMediaContent(port, shared, modifier, options) },
        presentation = { shared ->
            val display by port.remoteDisplay.collectAsState()
            val current = display?.takeIf { it.authorization == shared.authorization }
            UiRemotePresentation(size = current?.size, input = current?.input ?: UiRemoteInputCapabilities(),
                minimized = window.isMinimized,
                minimize = { window.isMinimized = true }, restore = { window.isMinimized = false },
                maximize = { window.placement = if (window.placement == WindowPlacement.Maximized) WindowPlacement.Floating else WindowPlacement.Maximized },
                windowMaximized = window.placement == WindowPlacement.Maximized)
        },
    )
}
