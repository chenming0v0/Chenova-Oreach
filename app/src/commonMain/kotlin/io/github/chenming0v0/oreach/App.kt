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
import io.github.chenming0v0.oreach.domain.AccountStore
import io.github.chenming0v0.oreach.domain.ConnectionStore
import io.github.chenming0v0.oreach.domain.ThemeMode
import io.github.chenming0v0.oreach.ui.AccountScreen
import io.github.chenming0v0.oreach.ui.ConnectScreen
import io.github.chenming0v0.oreach.ui.ConnectionDraft
import io.github.chenming0v0.oreach.ui.Destination
import io.github.chenming0v0.oreach.ui.Hint
import io.github.chenming0v0.oreach.ui.HostScreen
import io.github.chenming0v0.oreach.ui.ProfileDraft
import io.github.chenming0v0.oreach.ui.SettingsScreen
import io.github.chenming0v0.oreach.ui.navigationIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.NavigationRail
import top.yukonga.miuix.kmp.basic.NavigationRailItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.lightColorScheme

@Composable
fun OreachApp(engine: EnginePort, secrets: SecretStore) {
    val scope = rememberCoroutineScope()
    val connections = remember(engine, scope) { ConnectionStore(engine, scope) }
    val accounts = remember(engine, secrets, scope) { AccountStore(engine, secrets, scope) }
    val connection by connections.state.collectAsState()
    val account by accounts.state.collectAsState()
    var theme by remember { mutableStateOf(ThemeMode.System) }
    var preferenceError by remember { mutableStateOf<String?>(null) }
    var destination by remember { mutableStateOf(Destination.Connect) }
    val connectionDraft = remember { ConnectionDraft() }
    val profileDraft = remember { ProfileDraft() }
    val scrollStates = Destination.entries.associateWith { rememberScrollState() }

    LaunchedEffect(connections) { connections.observe() }
    LaunchedEffect(accounts) { accounts.load() }
    LaunchedEffect(secrets) {
        try {
            val saved = withContext(Dispatchers.Default) { secrets.read("theme") }
            theme = ThemeMode.entries.firstOrNull { it.name == saved } ?: ThemeMode.System
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (_: Exception) { preferenceError = "无法读取外观偏好，当前跟随系统。" }
    }
    val dark = when (theme) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
    MiuixTheme(colors = if (dark) darkColorScheme() else lightColorScheme()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val rail = maxWidth >= 600.dp
            val wide = maxWidth >= 1_000.dp
            Scaffold(
                topBar = { TopAppBar(title = "辰夕易达 · ${destination.label}", subtitle = connection.phase.label) },
                bottomBar = {
                    if (!rail) NavigationBar {
                        Destination.entries.forEach { item ->
                            NavigationBarItem(destination == item, { destination = item }, navigationIcons.getValue(item), item.label)
                        }
                    }
                },
            ) { padding ->
                Row(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
                    if (rail) NavigationRail(expanded = maxWidth >= 1_200.dp, defaultWindowInsetsPadding = false) {
                        Destination.entries.forEach { item ->
                            NavigationRailItem(destination == item, { destination = item }, navigationIcons.getValue(item), item.label)
                        }
                    }
                    Column(
                        Modifier.weight(1f).fillMaxSize().verticalScroll(scrollStates.getValue(destination)).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        preferenceError?.let { Hint(it) }
                        when (destination) {
                            Destination.Connect -> ConnectScreen(connection, connections, connectionDraft, wide)
                            Destination.Host -> HostScreen(connection, connections, connectionDraft)
                            Destination.Account -> AccountScreen(account, accounts, profileDraft, connection.info?.capabilities?.get("backend_api") == true)
                            Destination.Settings -> SettingsScreen(connection.info, theme) { mode ->
                                theme = mode
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.Default) { secrets.write("theme", mode.name) }
                                        preferenceError = null
                                    } catch (cancelled: CancellationException) { throw cancelled
                                    } catch (_: Exception) { preferenceError = "当前外观已应用，但保存偏好失败。" }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
