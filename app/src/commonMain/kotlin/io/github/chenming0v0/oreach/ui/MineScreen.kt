// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import io.github.chenming0v0.oreach.domain.IdentitySource
import io.github.chenming0v0.oreach.domain.PasswordDisplayResult
import io.github.chenming0v0.oreach.domain.ThemeMode
import kotlinx.coroutines.Job
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayDialog

@Composable
internal fun MineScreen(account: AccountState, accounts: AccountStore, info: EngineInfo?, theme: ThemeMode,
    onTheme: (ThemeMode) -> Unit, onServers: () -> Unit) {
    var identities by remember { mutableStateOf(false) }
    val identity = account.displayIdentity
    var passwordVisibility by remember(identity?.id, account.passwordDisplayRevision) {
        mutableStateOf(PasswordVisibilityState(identity?.id))
    }
    var passwordJob by remember(identity?.id, account.passwordDisplayRevision) { mutableStateOf<Job?>(null) }
    DisposableEffect(identity?.id, account.passwordDisplayRevision) {
        onDispose {
            passwordJob?.cancel()
            passwordJob = null
            passwordVisibility = passwordVisibility.hide()
        }
    }
    FeatureCard(onClick = { identities = true }) {
        Text(identity?.username ?: "未登录", fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
        identity?.let {
            Hint("${it.source.label} · ${it.sourceName}")
            Hint(if (account.pinnedIdentityId == it.id) "已置顶展示 · 切换身份  ›" else "自动选择身份 · 切换  ›")
        } ?: Hint("登录后展示账号身份  ›")
        account.identityMessage?.let { Hint(it) }
    }
    Section("账号与安全") {
        Action("管理登录身份", onClick = onServers)
        Hint("账号密码仅保存在设备加密凭据存储中，默认遮蔽。")
    }
    identity?.let { displayed ->
        Section("账号凭据") {
            SelectableValue("用户名", displayed.username)
            if (displayed.source == IdentitySource.Tailscale) {
                Hint("Tailscale 身份无密码凭据。")
            } else {
                if (!passwordVisibility.isRevealed) {
                    Hint("密码默认隐藏；点击后查看已保存状态。")
                } else {
                    when (val result = passwordVisibility.result) {
                        is PasswordDisplayResult.Saved -> SelectableValue("密码", result.value)
                        PasswordDisplayResult.NotSaved -> Hint("密码未保存，可重新登录保存。")
                        PasswordDisplayResult.NoPassword -> Hint("此身份没有账号密码。")
                        PasswordDisplayResult.Unavailable -> Hint("身份已变化或安全存储不可用，请重新选择后再试。")
                        null -> Hint("正在读取设备加密凭据…")
                    }
                }
                Action(if (passwordVisibility.isRevealed) "隐藏密码" else "显示密码",
                    enabled = passwordVisibility.isRevealed || !account.busy) {
                    if (passwordVisibility.isRevealed) {
                        passwordJob?.cancel()
                        passwordJob = null
                        passwordVisibility = passwordVisibility.hide()
                    } else {
                        passwordVisibility = passwordVisibility.beginReveal()
                        passwordJob = accounts.loadDisplayedPassword(displayed.id, account.passwordDisplayRevision) { result ->
                            passwordVisibility = passwordVisibility.finishReveal(displayed.id, result)
                        }
                    }
                }
            }
        }
    }
    SettingsScreen(info, theme, onTheme)
    OverlayDialog(show = identities, title = "展示哪个身份", onDismissRequest = { identities = false }) {
        Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()).semantics {
            contentDescription = if (account.busy) "账号身份同步中" else "可选择的展示身份"
        }, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Hint("自动优先级：官方账号 › 自建账号 › Tailscale；同类优先最近登录。展示身份与连接线路分别选择。")
            Action((if (account.pinnedIdentityId == null) "✓  " else "") + "自动选择", enabled = !account.busy) { accounts.pinIdentity(null); identities = false }
            account.identities.forEach { candidate ->
                val valid = candidate.validAt(account.now)
                Action((if (account.pinnedIdentityId == candidate.id) "✓  " else "") + "${candidate.username} · ${candidate.sourceName}",
                    enabled = valid && !account.busy) { accounts.pinIdentity(candidate.id); identities = false }
                Hint(if (valid) candidate.source.label else "未登录 · ${candidate.status.label}")
            }
            if (account.identities.isEmpty()) Hint("未登录")
            Action("前往登录") { identities = false; onServers() }
            Action("关闭") { identities = false }
        }
    }
    NoticeCard(account.notice)
}
