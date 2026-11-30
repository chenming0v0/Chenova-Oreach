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
import androidx.compose.runtime.DisposableEffect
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
import io.github.chenming0v0.oreach.domain.TailnetApprovalStore
import io.github.chenming0v0.oreach.domain.TAILSCALE_IDENTITY
import io.github.chenming0v0.oreach.ui.TailnetMediaPanel
import io.github.chenming0v0.oreach.domain.MediaPlatformPort
import io.github.chenming0v0.oreach.domain.MediaStore
import io.github.chenming0v0.oreach.domain.MediaRole
import io.github.chenming0v0.oreach.domain.MediaPhase
import io.github.chenming0v0.oreach.domain.SessionPurpose
import io.github.chenming0v0.oreach.ui.MediaContent
import io.github.chenming0v0.oreach.ui.MediaSessionPanel
import io.github.chenming0v0.oreach.ui.MediaNavigationStatus
import io.github.chenming0v0.oreach.domain.LocalDevice
import io.github.chenming0v0.oreach.domain.ControlSessionStore
import io.github.chenming0v0.oreach.domain.TailscaleStore
import io.github.chenming0v0.oreach.ui.ControlSessionsPanel
import io.github.chenming0v0.oreach.ui.TailscalePanel
import io.github.chenming0v0.oreach.domain.AccountStore
import io.github.chenming0v0.oreach.domain.ConnectionStore
import io.github.chenming0v0.oreach.domain.DeviceLibrary
import io.github.chenming0v0.oreach.domain.LinkPhase
import io.github.chenming0v0.oreach.domain.SavedDevice
import io.github.chenming0v0.oreach.domain.ServerProfile
import io.github.chenming0v0.oreach.domain.ThemeMode
import io.github.chenming0v0.oreach.domain.ThemePreferences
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock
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
    val media = remember(engine, scope, mediaPlatform) { MediaStore(engine, scope, mediaPlatform) }
    val mediaState by media.state.collectAsState()
    val connections = remember(engine, secrets, scope, media) { ConnectionStore(engine, scope, secrets, media = media) }
    val accounts = remember(engine, secrets, scope, officialServer, localDevice) { AccountStore(engine, secrets, scope, officialServer = officialServer, localDevice = localDevice) }
    val tunnels = remember(engine, scope) { TailscaleStore(engine, scope) }
    val sessions = remember(engine, connections, scope) { ControlSessionStore(engine, connections, scope) }
    val tunnel by tunnels.state.collectAsState()
    val approval by sessions.state.collectAsState()
    val tailnetApprovals = remember(engine, connections, scope) { TailnetApprovalStore(engine, connections, scope) }
    val tailnetApproval by tailnetApprovals.state.collectAsState()
    val library = remember(secrets, scope) { DeviceLibrary(secrets, scope) }
    val preferences = remember(secrets) { ThemePreferences(secrets) }
    val preferenceGate = remember(secrets) { Mutex() }
    val connection by connections.state.collectAsState()
    val account by accounts.state.collectAsState()
    val saved by library.state.collectAsState()
    var theme by remember { mutableStateOf(ThemeMode.Dark) }
    var preferenceError by remember { mutableStateOf<String?>(null) }
    var destination by remember { mutableStateOf(Destination.Devices) }
    var now by remember { mutableStateOf(Clock.System.now().toEpochMilliseconds()) }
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

    LaunchedEffect(connections) { connections.observe() }
    LaunchedEffect(media) { media.observe() }
    DisposableEffect(media) { onDispose { media.detach() } }
    LaunchedEffect(accounts) { accounts.load() }
    LaunchedEffect(library) { library.load() }
    LaunchedEffect(account.loaded, connection.info?.capabilities?.get("backend_api")) {
        if (account.loaded && connection.info?.capabilities?.get("backend_api") == true) {
            accounts.refreshAccounts()
            while (true) { delay(60_000); accounts.refreshAccounts() }
        }
    }
    LaunchedEffect(accounts) {
        while (true) {
            delay(5_000)
            now = Clock.System.now().toEpochMilliseconds()
            accounts.expireIdentities()
        }
    }
    LaunchedEffect(accounts, sessions) {
        while (true) { delay(4_000); accounts.refreshControls() }
    }
    LaunchedEffect(tunnels, tunnel.initialized) {
        if (tunnel.initialized) while (true) { delay(5_000); tunnels.refresh() }
    }
    LaunchedEffect(tailnetApprovals, tunnel.loggedIn, tunnel.loginAt, tunnel.addresses) {
        tailnetApprovals.updateTailscale(tunnel)
        if (tunnel.loggedIn) while (true) { tailnetApprovals.refresh(); delay(2_000) }
    }
    LaunchedEffect(tunnel.identity, account.loaded, tunnel.initialized, tunnel.notice) {
        if (account.loaded && (tunnel.initialized || tunnel.notice != null)) accounts.updateTailscale(tunnel.identity)
    }
    LaunchedEffect(account, connection.info, connection.latency, tunnel) {
        connections.updateRoutes(account, tunnel)
        sessions.updateAccount(account)
        media.updateAccount(account)
    }
    LaunchedEffect(connection.selectedDevice?.trustKey) {
        connection.selectedDevice?.let { device -> connections.discoverRoutes(device.id, port = connectionDraft.tailnetMediaPort, purpose = SessionPurpose.RemoteControl) }
    }
    LaunchedEffect(connection.phase, connection.activeRouteId) {
        if (connection.phase == LinkPhase.TransportReady) connection.peerDeviceId?.let { peer ->
            val name = tunnel.peers.firstOrNull { it.id == peer }?.name ?: peer
            library.connected(SavedDevice(peer, name, io.github.chenming0v0.oreach.domain.TAILSCALE_IDENTITY), Clock.System.now().toEpochMilliseconds())
        }
    }
    LaunchedEffect(connection.sessionId) {
        if (connection.phase == LinkPhase.Connected) connection.authenticatedPeer?.let { library.connected(it.device, Clock.System.now().toEpochMilliseconds()) }
    }
    LaunchedEffect(mediaState.phase, mediaState.authorization?.sessionId) {
        if (mediaState.phase == MediaPhase.Streaming) {
            connection.authenticatedPeer?.let { library.connected(it.device, Clock.System.now().toEpochMilliseconds()) }
            connection.tailnetSession?.let { library.connected(SavedDevice(it.peerId, it.peerName, TAILSCALE_IDENTITY), Clock.System.now().toEpochMilliseconds()) }
        }
    }
    LaunchedEffect(preferences) {
        try { theme = withContext(Dispatchers.Default) { preferences.load() }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (_: Exception) { preferenceError = "无法读取外观偏好，当前使用深色。" }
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
                                theme = mode
                                scope.launch {
                                    try {
                                        preferenceGate.withLock { withContext(Dispatchers.Default) { preferences.save(mode) } }
                                        preferenceError = null
                                    } catch (cancelled: CancellationException) { throw cancelled
                                    } catch (_: Exception) { preferenceError = "当前外观已应用，但保存偏好失败。" }
                                }
                            }, onServers = onServers)
                        }
                    }
                }
            }
        }
    }
}
