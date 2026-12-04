// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.domain.TAILSCALE_IDENTITY
import io.github.chenming0v0.oreach.ui.TailnetMediaPanel
import io.github.chenming0v0.oreach.domain.MediaPlatformPort
import io.github.chenming0v0.oreach.domain.MediaRole
import io.github.chenming0v0.oreach.domain.SessionPurpose
import io.github.chenming0v0.oreach.ui.MediaContent
import io.github.chenming0v0.oreach.ui.MediaSessionPanel
import io.github.chenming0v0.oreach.ui.MediaNavigationStatus
import io.github.chenming0v0.oreach.domain.LocalDevice
import io.github.chenming0v0.oreach.ui.ControlSessionsPanel
import io.github.chenming0v0.oreach.ui.TailscalePanel
import io.github.chenming0v0.oreach.domain.SavedDevice
import io.github.chenming0v0.oreach.domain.ServerProfile
import io.github.chenming0v0.oreach.domain.ThemeMode
import io.github.chenming0v0.oreach.ui.AccountScreen
import io.github.chenming0v0.oreach.ui.ComponentTokens
import io.github.chenming0v0.oreach.ui.ConnectScreen
import io.github.chenming0v0.oreach.ui.ConnectionDraft
import io.github.chenming0v0.oreach.ui.Destination
import io.github.chenming0v0.oreach.ui.DevicesScreen
import io.github.chenming0v0.oreach.ui.Hint
import io.github.chenming0v0.oreach.ui.HostScreen
import io.github.chenming0v0.oreach.ui.MineScreen
import io.github.chenming0v0.oreach.ui.OreachTheme
import io.github.chenming0v0.oreach.ui.ProfileDraft
import io.github.chenming0v0.oreach.ui.RouteCard
import io.github.chenming0v0.oreach.ui.SavedDevices
import io.github.chenming0v0.oreach.ui.navigationIcons
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.NavigationRail
import top.yukonga.miuix.kmp.basic.NavigationRailItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.TopAppBar

@Composable
fun OreachApp(engine: EnginePort, secrets: SecretStore, officialServer: ServerProfile? = null, localDevice: LocalDevice? = null,
    mediaPlatform: MediaPlatformPort? = null, mediaContent: MediaContent? = null) {
    val scope = rememberCoroutineScope()
    val runtime = rememberUiRuntime(engine, secrets, officialServer, localDevice, mediaPlatform)
    val current by runtime.state.collectAsState()
    val media = runtime.media
    val mediaState = current.media
    val connections = runtime.connections
    val accounts = runtime.accounts
    val tunnels = runtime.tunnels
    val sessions = runtime.approvals
    val tailnetApprovals = runtime.tailnetApprovals
    val library = runtime.library
    val tunnel = current.tailscale
    val approval = current.approval
    val tailnetApproval = current.tailnetApproval
    val connection = current.connection
    val account = current.account
    val saved = current.library
    val theme = current.theme
    val preferenceError = current.preferenceError
    var destination by remember { mutableStateOf(Destination.Devices) }
    val now = current.nowMillis
    val connectionDraft = remember { ConnectionDraft() }
    val profileDraft = remember { ProfileDraft() }
    val scrollStates = Destination.entries.associateWith { rememberScrollState() }
    val onServers = { destination = Destination.Servers }
    val onAssist: (String) -> Unit = { id ->
        connectionDraft.targetDeviceId = id
        connections.selectDeviceId(id, account.devices.map { SavedDevice(it.id, it.name, it.profileId) } +
            tunnel.peers.map { SavedDevice(it.id, it.name, TAILSCALE_IDENTITY) })
        destination = Destination.Assistance
    }
    val onSavedAssist: (SavedDevice) -> Unit = { device ->
        connectionDraft.targetDeviceId = device.id
        connections.selectDevice(device)
        destination = Destination.Assistance
    }

    LaunchedEffect(connection.selectedDevice?.trustKey) {
        connection.selectedDevice?.let { device -> connections.discoverRoutes(device.id,
            port = connectionDraft.tailnetMediaPort, purpose = SessionPurpose.RemoteControl) }
    }
    val dark = when (theme) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    OreachTheme(dark) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val rail = maxWidth >= 600.dp
            val wide = maxWidth >= 1_000.dp
            val expandedRail = maxWidth >= 1_200.dp
            Scaffold(
                topBar = { TopAppBar(title = destination.label, subtitle = "辰夕易达 · ${if (mediaState.retainsResources) mediaState.phase.label else connection.phase.label}") },
                bottomBar = {
                    if (!rail) NavigationBar {
                        Destination.entries.forEach { item ->
                            NavigationBarItem(destination == item, { destination = item }, navigationIcons.getValue(item), item.label)
                        }
                    }
                },
            ) { padding ->
                Row(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
                    if (rail) NavigationRail(expanded = expandedRail, defaultWindowInsetsPadding = false) {
                        Destination.entries.forEach { item ->
                            NavigationRailItem(destination == item, { destination = item }, navigationIcons.getValue(item), item.label)
                        }
                    }
                    Column(
                        Modifier.weight(1f).fillMaxSize().verticalScroll(scrollStates.getValue(destination)).padding(if (rail) 24.dp else 16.dp),
                        verticalArrangement = Arrangement.spacedBy(ComponentTokens.pageGap),
                    ) {
                        preferenceError?.let { Hint(it) }
                        MediaNavigationStatus(connection, connections, account, mediaState, tailnetApproval, now) { destination = Destination.Assistance }
                        MediaSessionPanel(mediaState, media, mediaContent)
                        when (destination) {
                            Destination.Devices -> DevicesScreen(account, accounts, connection, library, saved, now, onServers, onAssist, tunnel)
                            Destination.Assistance -> {
                                RouteCard(connection, connections, now, onServers)
                                ConnectScreen(connection, connections, connectionDraft, wide, mediaState, now)
                                SavedDevices(saved, onSavedAssist)
                                ControlSessionsPanel(account, accounts, approval, sessions, connection.canStart && !mediaState.retainsResources, now, media.available(MediaRole.Host))
                                TailnetMediaPanel(tunnel, tailnetApproval, tailnetApprovals, connections.canApproveTailnet(), media.available(MediaRole.Host), now)
                                HostScreen(connection, connections, connectionDraft)
                            }
                            Destination.Servers -> {
                                AccountScreen(account, accounts, profileDraft, connection.info?.capabilities?.get("backend_api") == true)
                                RouteCard(connection, connections, now, onServers)
                                TailscalePanel(tunnel, tunnels, now, onSavedAssist)
                            }
                            Destination.Mine -> MineScreen(account, accounts, connection.info, theme, onTheme = { mode ->
                                scope.launch { runtime.dispatch(UiAction.SetTheme(mode)) }
                            }, onServers = onServers)
                        }
                    }
                }
            }
        }
    }
}
