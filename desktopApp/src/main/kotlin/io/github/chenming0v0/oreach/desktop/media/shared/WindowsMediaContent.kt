// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.graphics.Color
import io.github.chenming0v0.oreach.domain.MediaUiState
import io.github.chenming0v0.oreach.ui.session.RemoteSurfaceOptions

/** 内嵌原生画面面板；在 start 收到 authorization 后立即挂载，不随导航或遮罩销毁。 */
@Composable
internal fun WindowsMediaContent(port: WindowsMediaPlatformPort, state: MediaUiState, modifier: Modifier) =
    WindowsMediaContent(port, state, modifier, null)

@Composable
internal fun WindowsMediaContent(port: WindowsMediaPlatformPort, state: MediaUiState, modifier: Modifier,
    options: RemoteSurfaceOptions?) {
    val panel by port.surfacePanel.collectAsState()
    LaunchedEffect(port, state, options) { port.present(state, options) }
    Box(modifier.background(Color.Black)) {
        val active = panel
        if (active != null) {
            key(active) {
                SwingPanel(
                    factory = { active },
                    modifier = Modifier.fillMaxSize(),
                    background = Color.Black,
                    update = {
                        it.revalidate()
                        if (state.canPresent && options?.nativePointerEnabled == true) {
                            it.components.firstOrNull()?.requestFocusInWindow()
                        }
                    },
                )
            }
        }
    }
}
