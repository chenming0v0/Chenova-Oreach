// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.desktop.media.app.MediaButton
import io.github.chenming0v0.oreach.domain.MediaUiState
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text

/** 画面所有者在start收到authorization后准备，不等待target，也不随导航销毁。 */
@Composable
internal fun WindowsMediaContent(port: WindowsMediaPlatformPort, state: MediaUiState, modifier: Modifier) =
    WindowsMediaContent(port, state, modifier, null)

@Composable
internal fun WindowsMediaContent(port: WindowsMediaPlatformPort, state: MediaUiState, modifier: Modifier,
    options: io.github.chenming0v0.oreach.ui.session.RemoteSurfaceOptions?) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(port, state, options) { port.present(state, options) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(state.phase.label)
        Text("远程画面使用独立窗口；切换页面仍保留连接。")
        MediaButton("显示画面窗口", "shared-media-window", state.authorization != null && !state.stopping) {
            scope.launch { port.showSurface() }
        }
    }
}
