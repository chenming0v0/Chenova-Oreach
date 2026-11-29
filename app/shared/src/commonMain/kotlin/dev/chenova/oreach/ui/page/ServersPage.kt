// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.page

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.chenova.oreach.LocalEngine
import dev.chenova.oreach.ui.icon.AppIcons
import dev.chenova.oreach.ui.model.LoginKind
import dev.chenova.oreach.ui.model.ServerProfile
import dev.chenova.oreach.ui.model.TofuChallenge
import dev.chenova.oreach.ui.state.AppUiState
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.FloatingActionButton
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 服务器页：官方 / 自建 / Tailscale 三组，展示登录状态与延迟。
 * 自建服务器支持多个配置档，添加后首次连接走 TOFU 指纹确认。
 */
@Composable
fun ServersPage(uiState: AppUiState) {
    val servers by uiState.servers.collectAsState()
    val account by uiState.account.collectAsState()
    val tofu by uiState.tofu.collectAsState()
    var showAddSheet by remember { mutableStateOf(false) }
    var showTsSheet by remember { mutableStateOf(false) }
    var tsError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val engine = LocalEngine.current

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = "服务器",
            actions = {
                FloatingActionButton(onClick = { showAddSheet = true }) {
                    Icon(imageVector = AppIcons.Plus, contentDescription = "添加服务器")
                }
            },
        )
        Box(Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
            ) {
                item(key = "official-title") { SmallTitle("官方服务器") }
                item(key = "official") {
                    Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                        val official = account.accountOf(LoginKind.OFFICIAL)
                        ServerRow(
                            title = "MoFo 公益服务器",
                            summary = if (official?.loggedIn == true) {
                                "官方账号 ${official.displayName} · 免配置"
                            } else {
                                "由社区运营 · 未登录"
                            },
                            status = if (official?.loggedIn == true) "已登录" else "未登录",
                            statusPrimary = official?.loggedIn == true,
                            latencyMs = null,
                        )
                    }
                }

                item(key = "self-title") { SmallTitle("自建服务器") }
                val selfHosted = servers.filterIsInstance<ServerProfile.SelfHosted>()
                if (selfHosted.isEmpty()) {
                    item(key = "self-empty") {
                        Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                            Text(
                                "暂无自建服务器，点右上角 + 添加",
                                Modifier.padding(16.dp),
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                } else {
                    items(selfHosted.size, key = { selfHosted[it].id }) { index ->
                        val profile = selfHosted[index]
                        val selfAccount = account.accountOf(LoginKind.SELF_HOSTED)
                        val loggedIn = selfAccount?.loggedIn == true && selfAccount.serverName == profile.label
                        Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                            ServerRow(
                                title = profile.label,
                                summary = buildString {
                                    append(profile.url)
                                    if (profile.username.isNotBlank()) append(" · 账号 ${profile.username}")
                                    if (loggedIn) {
                                        selfAccount.maskedPassword?.let { append(" · 密码 $it") }
                                    }
                                    profile.fingerprint?.let { append(" · 指纹 ${it.take(8)}…") }
                                    if (profile.fingerprintPending) append(" · 待确认指纹")
                                },
                                status = when {
                                    loggedIn -> "已登录"
                                    profile.fingerprintPending -> "待确认"
                                    else -> "未登录"
                                },
                                statusPrimary = loggedIn,
                                latencyMs = null,
                                onDelete = { uiState.removeSelfHostedServer(profile.id) },
                            )
                        }
                    }
                }

                item(key = "ts-title") { SmallTitle("Tailscale") }
                item(key = "ts") {
                    Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                        val ts = account.accountOf(LoginKind.TAILSCALE)
                        ServerRow(
                            title = ts?.displayName?.takeIf { ts.loggedIn } ?: "未登录",
                            summary = if (ts?.loggedIn == true) {
                                "tailnet 直连 · ${ts.serverName ?: "tailnet"}"
                            } else {
                                "登录 Tailscale 后可直接用 tailnet IP 连接"
                            },
                            status = if (ts?.loggedIn == true) "已登录" else "未登录",
                            statusPrimary = ts?.loggedIn == true,
                            latencyMs = null,
                            onClick = { showTsSheet = true },
                        )
                    }
                }
            }

            if (showAddSheet) {
                AddServerSheet(
                    onDismiss = { showAddSheet = false },
                    onAdd = { label, url, username, password, fingerprint ->
                        uiState.addSelfHostedServer(
                            label = label,
                            url = url,
                            username = username,
                            fingerprint = fingerprint.ifBlank { null },
                        )
                        scope.launch { engine.addSelfHostedServer(label, url, username, password) }
                        showAddSheet = false
                    },
                )
            }

            if (showTsSheet) {
                TailscaleLoginSheet(
                    error = tsError,
                    onDismiss = {
                        showTsSheet = false
                        tsError = null
                    },
                    onSubmit = { authKey ->
                        scope.launch {
                            tsError = null
                            uiState.loginTailscale(authKey)
                                .onSuccess { showTsSheet = false }
                                .onFailure { tsError = it.message ?: "Tailscale 登录失败" }
                        }
                    },
                )
            }

            tofu?.let { challenge ->
                TofuDialog(
                    challenge = challenge,
                    onConfirm = {
                        scope.launch { engine.confirmFingerprint(challenge.serverId, true) }
                    },
                    onDismiss = {
                        scope.launch { engine.confirmFingerprint(challenge.serverId, false) }
                    },
                )
            }
        }
    }
}

@Composable
private fun ServerRow(
    title: String,
    summary: String,
    status: String,
    statusPrimary: Boolean,
    latencyMs: Int?,
    onDelete: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    BasicComponent(
        title = title,
        summary = summary,
        startAction = {
            Icon(
                imageVector = AppIcons.Server,
                contentDescription = null,
                tint = MiuixTheme.colorScheme.primary,
            )
        },
        endActions = {
            StatusChip(status, statusPrimary)
            onDelete?.let {
                TextButton(
                    text = "删除",
                    onClick = it,
                )
            }
            if (latencyMs != null) {
                Text(
                    "$latencyMs ms",
                    style = MiuixTheme.textStyles.footnote2,
                    color = Color(0xFF2E7D32),
                    modifier = Modifier
                        .background(Color(0xFF2E7D32).copy(alpha = 0.12f), RoundedCornerShape(999.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        },
        onClick = onClick,
    )
}

@Composable
private fun TailscaleLoginSheet(
    error: String?,
    onDismiss: () -> Unit,
    onSubmit: (authKey: String) -> Unit,
) {
    var authKey by remember { mutableStateOf("") }
    OverlayBottomSheet(
        show = true,
        title = "登录 Tailscale",
        onDismissRequest = onDismiss,
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TextField(
                value = authKey,
                onValueChange = { authKey = it },
                label = "Tailscale auth key（tskey-...）",
                singleLine = true,
            )
            Text(
                "进程内接入 tailnet，不占用系统 VPN；auth key 仅保存在本机。",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            error?.let {
                Text(it, style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.error)
            }
            Button(
                onClick = { onSubmit(authKey.trim()) },
                enabled = authKey.startsWith("tskey-"),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("登录并启动 tailnet")
            }
        }
    }
}

@Composable
private fun StatusChip(text: String, primary: Boolean) {
    val color = if (primary) Color(0xFF2E7D32) else MiuixTheme.colorScheme.onSurfaceVariantSummary
    Text(
        text,
        style = MiuixTheme.textStyles.footnote2,
        color = color,
        modifier = Modifier
            .background(color.copy(alpha = 0.12f), RoundedCornerShape(999.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
private fun AddServerSheet(
    onDismiss: () -> Unit,
    onAdd: (label: String, url: String, username: String, password: String, fingerprint: String) -> Unit,
) {
    var label by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("https://") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var fingerprint by remember { mutableStateOf("") }

    OverlayBottomSheet(
        show = true,
        title = "添加自建服务器",
        onDismissRequest = onDismiss,
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TextField(value = label, onValueChange = { label = it }, label = "名称", singleLine = true)
            TextField(value = url, onValueChange = { url = it }, label = "服务器 URL（https://）", singleLine = true)
            TextField(value = username, onValueChange = { username = it }, label = "账号", singleLine = true)
            TextField(
                value = password,
                onValueChange = { password = it },
                label = "密码",
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
            )
            TextField(
                value = fingerprint,
                onValueChange = { fingerprint = it },
                label = "证书指纹（自签时填写，可空）",
                singleLine = true,
            )
            Button(
                onClick = { onAdd(label, url, username, password, fingerprint) },
                enabled = label.isNotBlank() && url.startsWith("https://") && username.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("保存")
            }
            Text(
                "首次连接时将要求确认服务器证书指纹（TOFU）",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

@Composable
private fun TofuDialog(
    challenge: TofuChallenge,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    OverlayDialog(
        show = true,
        title = if (challenge.isFirstTrust) "信任此服务器？" else "证书指纹已变更",
        summary = "服务器 ${challenge.url}\n\n" +
            "指纹：${challenge.fingerprint.chunked(4).joinToString(" ")}\n\n" +
            if (challenge.isFirstTrust) {
                "请与部署 TUI 输出的指纹核对后信任。"
            } else {
                "与上次记录不一致，可能是服务器换了证书，也可能有中间人。无法确认请拒绝。"
            },
        onDismissRequest = onDismiss,
    ) {
        Row(
            Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TextButton(text = "拒绝", onClick = onDismiss, modifier = Modifier.weight(1f))
            Button(onClick = onConfirm, modifier = Modifier.weight(1f)) {
                Text("信任")
            }
        }
    }
}
