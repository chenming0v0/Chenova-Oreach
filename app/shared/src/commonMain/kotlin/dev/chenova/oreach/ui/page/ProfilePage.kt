// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.page

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.chenova.oreach.ui.component.GlassCard
import dev.chenova.oreach.ui.component.RoutePickerSheet
import dev.chenova.oreach.ui.icon.AppIcons
import dev.chenova.oreach.ui.model.LoginKind
import dev.chenova.oreach.ui.model.ServerProfile
import dev.chenova.oreach.ui.model.groupRoutes
import dev.chenova.oreach.ui.model.label
import dev.chenova.oreach.ui.state.AppUiState
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlinx.coroutines.launch

/**
 * 我的：头像 + 主账号 + 菜单列表。
 * 主账号默认按 官方 > 自建 TUI > Tailscale 显示，用户可手动指定。
 */
@Composable
fun ProfilePage(
    uiState: AppUiState,
    onOpenServers: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val account by uiState.account.collectAsState()
    val routes by uiState.routes.collectAsState()
    val selectedRouteId by uiState.selectedRouteId.collectAsState()
    var preferenceVisible by remember { mutableStateOf(false) }
    var routePickerVisible by remember { mutableStateOf(false) }
    var loginKind by remember { mutableStateOf<LoginKind?>(null) }
    var loginError by remember { mutableStateOf<String?>(null) }
    var loginBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val servers by uiState.servers.collectAsState()
    val selfServer = servers.filterIsInstance<ServerProfile.SelfHosted>().firstOrNull()
    val loggedIn = account.accounts.any { it.loggedIn }
    val primary = account.primaryAccount()
    val selectedRoute = routes.firstOrNull { it.id == selectedRouteId }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = "我的")
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
        ) {
            item(key = "header") {
                GlassCard {
                    Row(
                        Modifier.fillMaxWidth().padding(18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.linearGradient(
                                        listOf(Color(0xFF3F6BFF), Color(0xFF8A6BFF)),
                                    ),
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                primary?.displayName?.take(1) ?: "未",
                                style = MiuixTheme.textStyles.title2,
                                color = Color.White,
                            )
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                primary?.displayName ?: "未登录",
                                style = MiuixTheme.textStyles.title4,
                            )
                            Text(
                                primary?.let { it.kind.label() } ?: "点击登录账号",
                                style = MiuixTheme.textStyles.footnote1,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        Icon(
                            imageVector = AppIcons.Chevron,
                            contentDescription = null,
                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            item(key = "accounts-title") { SmallTitle("登录账号") }
            item(key = "accounts") {
                Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    account.accounts.forEachIndexed { index, item ->
                        BasicComponent(
                            title = item.kind.label(),
                            summary = when {
                                !item.loggedIn -> "未登录"
                                item.kind == LoginKind.SELF_HOSTED ->
                                    "${item.serverName ?: "自建服务器"} · ${item.displayName} · 密码 ${item.maskedPassword ?: "••••••"}"
                                item.kind == LoginKind.TAILSCALE ->
                                    "${item.serverName ?: "tailnet"} · ${item.displayName}"
                                else -> item.displayName
                            },
                            startAction = {
                                Icon(
                                    imageVector = when (item.kind) {
                                        LoginKind.OFFICIAL -> AppIcons.Server
                                        LoginKind.SELF_HOSTED -> AppIcons.Home
                                        LoginKind.TAILSCALE -> AppIcons.Device
                                        LoginKind.NONE -> AppIcons.Info
                                    },
                                    contentDescription = null,
                                    tint = MiuixTheme.colorScheme.primary,
                                )
                            },
                            onClick = {
                                if (item.kind != LoginKind.TAILSCALE) {
                                    loginKind = item.kind
                                    loginError = null
                                }
                            },
                        )
                        if (index != account.accounts.lastIndex) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(start = 56.dp)
                                    .height(1.dp)
                                    .background(MiuixTheme.colorScheme.dividerLine),
                            )
                        }
                    }
                    if (loggedIn) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(start = 56.dp)
                                .height(1.dp)
                                .background(MiuixTheme.colorScheme.dividerLine),
                        )
                        BasicComponent(
                            title = "退出登录",
                            summary = primary?.displayName,
                            onClick = { uiState.logout() },
                        )
                    }
                }
            }

            item(key = "prefs-title") { SmallTitle("偏好") }
            item(key = "prefs") {
                Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    BasicComponent(
                        title = "账号显示优先级",
                        summary = account.preferredKind?.let { "手动：${it.label()}" }
                            ?: "默认：官方 > 自建服务器 > Tailscale",
                        startAction = {
                            Icon(
                                imageVector = AppIcons.Person,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                            )
                        },
                        onClick = { preferenceVisible = true },
                    )
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 56.dp)
                            .height(1.dp)
                            .background(MiuixTheme.colorScheme.dividerLine),
                    )
                    BasicComponent(
                        title = "线路偏好",
                        summary = selectedRoute?.let {
                            "${it.name}${it.latencyMs?.let { latency -> " · $latency ms" } ?: ""}"
                        } ?: "自动选择",
                        startAction = {
                            Icon(
                                imageVector = AppIcons.Assist,
                                contentDescription = null,
                                tint = MiuixTheme.colorScheme.primary,
                            )
                        },
                        onClick = { routePickerVisible = true },
                    )
                }
            }

            item(key = "more-title") { SmallTitle("更多") }
            item(key = "more") {
                Card(Modifier.fillMaxWidth()) {
                    MenuRow("我的服务器", AppIcons.Server, onOpenServers)
                    MenuRow("安全与密钥", AppIcons.Key) { }
                    MenuRow("设置", AppIcons.Settings, onOpenSettings)
                    MenuRow("帮助与反馈", AppIcons.Info) { }
                }
            }
        }
    }

    if (preferenceVisible) {
        PreferenceSheet(
            current = account.preferredKind,
            onSelect = {
                uiState.setPreferredLogin(it)
                preferenceVisible = false
            },
            onDismiss = { preferenceVisible = false },
        )
    }

    if (routePickerVisible) {
        RoutePickerSheet(
            groups = groupRoutes(routes),
            selectedId = selectedRouteId,
            onSelect = { route ->
                uiState.selectRoute(route)
                routePickerVisible = false
            },
            onDismiss = { routePickerVisible = false },
        )
    }

    loginKind?.let { kind ->
        AccountLoginSheet(
            kind = kind,
            defaultUrl = if (kind == LoginKind.SELF_HOSTED) selfServer?.url.orEmpty() else "",
            defaultUser = if (kind == LoginKind.SELF_HOSTED) selfServer?.username.orEmpty() else "",
            busy = loginBusy,
            error = loginError,
            onDismiss = {
                loginKind = null
                loginError = null
            },
            onSubmit = { url, username, password, register ->
                scope.launch {
                    loginBusy = true
                    loginError = null
                    val result = uiState.login(
                        kind,
                        url,
                        username,
                        password,
                        register,
                        certFingerprint = selfServer?.fingerprint,
                    )
                    loginBusy = false
                    result.onSuccess { loginKind = null }
                        .onFailure { loginError = it.message ?: "登录失败" }
                }
            },
        )
    }
}

@Composable
private fun AccountLoginSheet(
    kind: LoginKind,
    defaultUrl: String,
    defaultUser: String,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onSubmit: (url: String, username: String, password: String, register: Boolean) -> Unit,
) {
    var url by remember { mutableStateOf(defaultUrl) }
    var username by remember { mutableStateOf(defaultUser) }
    var password by remember { mutableStateOf("") }

    OverlayBottomSheet(
        show = true,
        title = if (kind == LoginKind.OFFICIAL) "登录官方账号" else "登录自建服务器",
        onDismissRequest = onDismiss,
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TextField(
                value = url,
                onValueChange = { url = it },
                label = "后端 URL（https://，本机可用 http://127.0.0.1）",
                singleLine = true,
            )
            TextField(
                value = username,
                onValueChange = { username = it },
                label = "账号",
                singleLine = true,
            )
            TextField(
                value = password,
                onValueChange = { password = it },
                label = "密码",
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
            )
            error?.let {
                Text(
                    it,
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.error,
                )
            }
            Button(
                onClick = { onSubmit(url.trim(), username.trim(), password, false) },
                enabled = !busy && url.isNotBlank() && username.isNotBlank() && password.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (busy) "登录中…" else "登录")
            }
            TextButton(
                text = "没有账号？注册并登录",
                onClick = { onSubmit(url.trim(), username.trim(), password, true) },
                enabled = !busy && url.isNotBlank() && username.isNotBlank() && password.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun MenuRow(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    BasicComponent(
        title = title,
        startAction = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MiuixTheme.colorScheme.primary,
            )
        },
        endActions = {
            Icon(
                imageVector = AppIcons.Chevron,
                contentDescription = null,
                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.size(16.dp),
            )
        },
        onClick = onClick,
    )
}

@Composable
private fun PreferenceSheet(
    current: LoginKind?,
    onSelect: (LoginKind?) -> Unit,
    onDismiss: () -> Unit,
) {
    OverlayBottomSheet(
        show = true,
        title = "账号显示优先级",
        onDismissRequest = onDismiss,
    ) {
        Column(
            Modifier.padding(horizontal = 16.dp).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            PreferenceRow("自动（官方 > 自建 > Tailscale）", current == null) { onSelect(null) }
            PreferenceRow("官方账号优先", current == LoginKind.OFFICIAL) { onSelect(LoginKind.OFFICIAL) }
            PreferenceRow("自建服务器优先", current == LoginKind.SELF_HOSTED) { onSelect(LoginKind.SELF_HOSTED) }
            PreferenceRow("Tailscale 优先", current == LoginKind.TAILSCALE) { onSelect(LoginKind.TAILSCALE) }
        }
    }
}

@Composable
private fun PreferenceRow(text: String, selected: Boolean, onClick: () -> Unit) {
    GlassCard(onClick = onClick) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text,
                style = MiuixTheme.textStyles.main,
                color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (selected) {
                Text("✓", color = MiuixTheme.colorScheme.primary, style = MiuixTheme.textStyles.main)
            }
        }
    }
}
