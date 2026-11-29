// SPDX-License-Identifier: AGPL-3.0-or-later

package dev.chenova.oreach.ui.page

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.chenova.oreach.LocalEngine
import dev.chenova.oreach.ui.icon.AppIcons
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

/** 服务器页：公益服务器 + 自建配置档 + 添加抽屉 + TOFU 指纹确认。 */
@Composable
fun ServersPage(uiState: AppUiState) {
    val servers by uiState.servers.collectAsState()
    val tofu by uiState.tofu.collectAsState()
    var showAddSheet by remember { mutableStateOf(false) }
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
                item(key = "community-title") { SmallTitle("公益服务器") }
                item(key = "community") {
                    Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                        ServerRow(servers.first { it is ServerProfile.Community })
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
                        Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                            ServerRow(selfHosted[index])
                        }
                    }
                }
            }

            if (showAddSheet) {
                AddServerSheet(
                    onDismiss = { showAddSheet = false },
                    onAdd = { label, url, username, password ->
                        uiState.addSelfHostedServer(label, url, username)
                        scope.launch { engine.addSelfHostedServer(label, url, username, password) }
                        showAddSheet = false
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
private fun ServerRow(profile: ServerProfile) {
    BasicComponent(
        title = when (profile) {
            is ServerProfile.Community -> "MoFo 公益服务器"
            is ServerProfile.SelfHosted -> profile.label
        },
        summary = when (profile) {
            is ServerProfile.Community -> "由社区运营 · 免登录可用"
            is ServerProfile.SelfHosted -> buildString {
                append(profile.url)
                profile.fingerprint?.let { append(" · 指纹 ${it.take(8)}…") }
                if (profile.fingerprintPending) append(" · 待确认指纹")
            }
        },
        startAction = {
            Icon(
                imageVector = AppIcons.Server,
                contentDescription = null,
                tint = MiuixTheme.colorScheme.primary,
            )
        },
    )
}

@Composable
private fun AddServerSheet(
    onDismiss: () -> Unit,
    onAdd: (label: String, url: String, username: String, password: String) -> Unit,
) {
    var label by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("https://") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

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
            Button(
                onClick = { onAdd(label, url, username, password) },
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
