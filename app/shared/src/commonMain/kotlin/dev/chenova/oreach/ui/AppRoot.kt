// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.chenova.oreach.ui.page.ConnectionPage
import dev.chenova.oreach.ui.page.DevicesPage
import dev.chenova.oreach.ui.page.ProfilePage
import dev.chenova.oreach.ui.page.RemoteAssistPage
import dev.chenova.oreach.ui.page.ServersPage
import dev.chenova.oreach.ui.page.SettingsPage
import dev.chenova.oreach.ui.state.AppUiState
import dev.chenova.oreach.ui.model.SessionState
import dev.chenova.oreach.ui.theme.AppBackground

/** 主页签。 */
enum class MainTab(val label: String) {
    Devices("我的设备"),
    Assist("远程协助"),
    Servers("服务器"),
    Profile("我的"),
}

/**
 * 应用根：M1 用轻量状态切换做导航（决策见 DECISIONS §7）。
 * 连接页是覆盖层，返回即回到主页签。
 */
@Composable
fun AppRoot(uiState: AppUiState) {
    var selectedTab by remember { mutableStateOf(MainTab.Devices) }
    var connectionTarget by remember { mutableStateOf<String?>(null) }
    var settingsVisible by remember { mutableStateOf(false) }
    val session by uiState.session.collectAsState()

    LaunchedEffect(Unit) {
        uiState.refreshAccount()
        uiState.refreshDevices()
        uiState.refreshLatencies()
    }

    LaunchedEffect(session) {
        val connected = session as? SessionState.Connected ?: return@LaunchedEffect
        uiState.recordConnection(
            host = connected.peerFingerprint,
            name = connected.peerName,
            fingerprint = connected.peerFingerprint,
        )
    }

    AppBackground {
        val target = connectionTarget
        if (target != null) {
            ConnectionPage(
                fingerprint = target,
                uiState = uiState,
                onBack = { connectionTarget = null },
            )
        } else if (settingsVisible) {
            SettingsPage(
                uiState = uiState,
                onBack = { settingsVisible = false },
            )
        } else {
            MainScaffold(
                selectedTab = selectedTab,
                onSelectTab = { selectedTab = it },
            ) {
                when (selectedTab) {
                    MainTab.Devices -> DevicesPage(
                        uiState = uiState,
                        onConnect = { connectionTarget = it },
                    )
                    MainTab.Assist -> RemoteAssistPage(
                        uiState = uiState,
                        onStart = { connectionTarget = it },
                    )
                    MainTab.Servers -> ServersPage(uiState = uiState)
                    MainTab.Profile -> ProfilePage(
                        uiState = uiState,
                        onOpenServers = { selectedTab = MainTab.Servers },
                        onOpenSettings = { settingsVisible = true },
                    )
                }
            }
        }
    }
}
