// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import dev.chenova.oreach.engine.EngineBridge
import dev.chenova.oreach.engine.HostBridge
import dev.chenova.oreach.engine.NoopEngineBridge
import dev.chenova.oreach.engine.NoopHostBridge
import dev.chenova.oreach.engine.NoopStreamingBridge
import dev.chenova.oreach.engine.StreamingBridge
import dev.chenova.oreach.ui.AppRoot
import dev.chenova.oreach.ui.state.AppUiState
import dev.chenova.oreach.ui.theme.MoFoTheme

/** 引擎桥接的全局入口，页面通过它触发连接/被控等动作。 */
val LocalEngine = staticCompositionLocalOf<EngineBridge> { NoopEngineBridge() }

/** Moonlight 串流入口。 */
val LocalStreaming = staticCompositionLocalOf<StreamingBridge> { NoopStreamingBridge() }

/** Sunshine 被控端入口。 */
val LocalHost = staticCompositionLocalOf<HostBridge> { NoopHostBridge() }

@Composable
fun MoFoApp(
    engine: EngineBridge,
    streaming: StreamingBridge = NoopStreamingBridge(),
    host: HostBridge = NoopHostBridge(),
) {
    val uiState = remember(engine) { AppUiState(engine) }
    MoFoTheme {
        CompositionLocalProvider(
            LocalEngine provides engine,
            LocalStreaming provides streaming,
            LocalHost provides host,
        ) {
            AppRoot(uiState)
        }
    }
}
