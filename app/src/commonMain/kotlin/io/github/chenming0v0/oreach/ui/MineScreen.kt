// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import io.github.chenming0v0.oreach.domain.AccountState
import io.github.chenming0v0.oreach.domain.AccountStore
import io.github.chenming0v0.oreach.domain.EngineInfo
import io.github.chenming0v0.oreach.domain.ThemeMode
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayDialog

@Composable
internal fun MineScreen(account: AccountState, accounts: AccountStore, info: EngineInfo?, theme: ThemeMode,
    onTheme: (ThemeMode) -> Unit, onServers: () -> Unit) {
    var identities by remember { mutableStateOf(false) }
    FeatureCard(onClick = { identities = true }) {
        Text(account.displayIdentity?.username ?: "未登录", fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
        account.displayIdentity?.let { identity ->
            Hint("${identity.source.label} · ${identity.sourceName}")
            Hint(if (account.pinnedIdentityId == identity.id) "已置顶展示 · 切换身份  ›" else "自动选择身份 · 切换  ›")
        } ?: Hint("登录后展示账号身份  ›")
        account.identityMessage?.let { Hint(it) }
    }
    Section("账号与安全") {
        Action("管理登录身份", onClick = onServers)
        Hint("账号密码仅用于本次登录。设备连接凭据在远程协助页单独管理。")
    }
    SettingsScreen(info, theme, onTheme)
    OverlayDialog(show = identities, title = "展示哪个身份", onDismissRequest = { identities = false }) {
        Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()).semantics {
            contentDescription = if (account.busy) "账号身份同步中" else "可选择的展示身份"
        }, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Hint("自动优先级：官方账号 › 自建账号 › Tailscale；同类优先最近登录。展示身份与连接线路分别选择。")
            Action((if (account.pinnedIdentityId == null) "✓  " else "") + "自动选择", enabled = !account.busy) { accounts.pinIdentity(null); identities = false }
            account.identities.forEach { identity ->
                val valid = identity.validAt(account.now)
                Action((if (account.pinnedIdentityId == identity.id) "✓  " else "") + "${identity.username} · ${identity.sourceName}",
                    enabled = valid && !account.busy) { accounts.pinIdentity(identity.id); identities = false }
                Hint(if (valid) identity.source.label else "未登录 · ${identity.status.label}")
            }
            if (account.identities.isEmpty()) Hint("未登录")
            Action("前往登录") { identities = false; onServers() }
            Action("关闭") { identities = false }
        }
    }
    NoticeCard(account.notice)
}
