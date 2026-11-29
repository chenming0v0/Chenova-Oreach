// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import dev.chenova.oreach.engine.EngineBridge
import dev.chenova.oreach.engine.NoopEngineBridge
import dev.chenova.oreach.ui.AppRoot
import dev.chenova.oreach.ui.state.AppUiState
import dev.chenova.oreach.ui.theme.MoFoTheme

/** 引擎桥接的全局入口，页面通过它触发连接/被控等动作。 */
val LocalEngine = staticCompositionLocalOf<EngineBridge> { NoopEngineBridge() }

@Composable
fun MoFoApp(engine: EngineBridge) {
    val uiState = remember(engine) { AppUiState(engine) }
    MoFoTheme {
        CompositionLocalProvider(LocalEngine provides engine) {
            AppRoot(uiState)
        }
    }
}
