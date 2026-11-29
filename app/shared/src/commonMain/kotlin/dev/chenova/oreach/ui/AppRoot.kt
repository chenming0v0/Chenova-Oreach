// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.chenova.oreach.ui.page.ConnectionPage
import dev.chenova.oreach.ui.page.HomePage
import dev.chenova.oreach.ui.page.ServersPage
import dev.chenova.oreach.ui.page.SettingsPage
import dev.chenova.oreach.ui.state.AppUiState
import dev.chenova.oreach.ui.theme.AppBackground

/** 主页签。 */
enum class MainTab(val label: String) {
    Home("设备"),
    Servers("服务器"),
    Settings("设置"),
}

/**
 * 应用根：M1 用轻量状态切换做导航（决策见 DECISIONS §7）。
 * 连接页是覆盖层，返回即回到主页签。
 */
@Composable
fun AppRoot(uiState: AppUiState) {
    var selectedTab by remember { mutableStateOf(MainTab.Home) }
    var connectionTarget by remember { mutableStateOf<String?>(null) }

    AppBackground {
        val target = connectionTarget
        if (target != null) {
            ConnectionPage(
                fingerprint = target,
                uiState = uiState,
                onBack = { connectionTarget = null },
            )
        } else {
            MainScaffold(
                selectedTab = selectedTab,
                onSelectTab = { selectedTab = it },
            ) {
                when (selectedTab) {
                    MainTab.Home -> HomePage(uiState = uiState, onConnect = { connectionTarget = it })
                    MainTab.Servers -> ServersPage(uiState = uiState)
                    MainTab.Settings -> SettingsPage(uiState = uiState)
                }
            }
        }
    }
}
