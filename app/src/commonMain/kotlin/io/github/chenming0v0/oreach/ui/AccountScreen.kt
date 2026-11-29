// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.AccountState
import io.github.chenming0v0.oreach.domain.AccountStore
import io.github.chenming0v0.oreach.domain.ServerProfile
import io.github.chenming0v0.oreach.domain.normalizeOrigin
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayDialog

internal class ProfileDraft {
    var name by mutableStateOf("")
    var url by mutableStateOf("")
    var pin by mutableStateOf("")
    var certificate by mutableStateOf("")
    var expanded by mutableStateOf(false)
    fun edit(profile: ServerProfile) {
        name = profile.name; url = profile.url; pin = profile.fingerprint
        certificate = profile.certificatePem; expanded = true
    }
    fun clear() { name = ""; url = ""; pin = ""; certificate = ""; expanded = true }
}

@Composable
internal fun AccountScreen(state: AccountState, store: AccountStore, draft: ProfileDraft, backendAvailable: Boolean) {
    Section("服务器与账号") {
        Hint("本地邀请连接无需账号。不同服务器拥有各自的账号与登录会话。")
        if (state.profiles.isEmpty()) Hint("公益服务器地址尚未发布。可在高级配置中添加自己的 HTTPS 服务器。")
        state.profiles.forEach { profile ->
            Action((if (profile.id == state.selectedId) "✓  " else "") + profile.name, enabled = !state.busy) { store.select(profile) }
        }
        state.selected?.let { profile ->
            SelectableValue("当前服务器", profile.url)
            Hint(if (profile.pinned) "信任模式：已确认的叶证书 SHA-256 指纹" else "信任模式：公共 CA 与主机名验证")
            if (profile.pinned) SelectableValue("当前受信指纹", profile.fingerprint)
        }
        Action("高级 · 添加服务器", enabled = !state.busy) { draft.clear() }
        state.selected?.let { profile ->
            Action("编辑当前服务器", enabled = !state.busy) { draft.edit(profile) }
        }
    }
    if (draft.expanded) ProfileEditor(state, store, draft)
    key(state.selectedId) {
        // 不使用 rememberSaveable；切页、切服务器及提交后即清空密码输入。
        var username by remember { mutableStateOf("") }
        var password by remember { mutableStateOf("") }
        Section("账号") {
            if (!backendAvailable) Hint("当前引擎尚未提供 HTTPS 账号接口。服务器配置可保存，账号验证将在引擎支持后开放。")
            if (state.username != null) {
                Text("已验证账号：${state.username}")
                state.accountId?.let { SelectableValue("账号 ID", it) }
            } else {
                if (state.hasStoredToken) Hint("发现此服务器的安全存储令牌；验证通过后才显示已登录。")
                Input("此服务器的用户名", username, { username = it }, enabled = !state.busy && backendAvailable)
                Input("密码", password, { password = it }, enabled = !state.busy && backendAvailable, password = true)
                Action("登录此服务器", enabled = backendAvailable && state.selected != null && !state.busy &&
                    username.isNotBlank() && password.isNotEmpty(), primary = true) {
                    store.login(username, password)
                    password = ""
                }
            }
            if (state.hasStoredToken) {
                Action("验证账号会话", enabled = backendAvailable && !state.busy) { store.verifyAccount() }
                Action("退出并清除本地令牌", enabled = !state.busy) { password = ""; store.logout() }
            }
            if (state.busy) Hint("正在处理，请稍候。")
            state.message?.let { Hint(it) }
        }
    }
    NoticeCard(state.notice)
}

@Composable
private fun ProfileEditor(state: AccountState, store: AccountStore, draft: ProfileDraft) {
    var confirmTrust by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val origin = runCatching { normalizeOrigin(draft.url) }.getOrNull()
    val previous = state.profiles.firstOrNull { it.url == origin }
    Section("高级服务器配置") {
        Input("显示名称", draft.name, { draft.name = it }, enabled = !state.busy)
        Input("HTTPS 地址（只填域名 / IP 与端口）", draft.url, { draft.url = it }, enabled = !state.busy)
        Hint("有效 CA 证书可留空以下两项。自签名服务器需从部署工具取得证书和指纹，核对后保存。")
        Input("叶证书 SHA-256 指纹（64 位十六进制）", draft.pin, { draft.pin = it }, enabled = !state.busy, multiline = true)
        Input("PEM 证书（自签名时按引擎要求提供）", draft.certificate, { draft.certificate = it }, enabled = !state.busy, multiline = true)
        Action("保存服务器", enabled = !state.busy && draft.url.isNotBlank() && draft.name.isNotBlank(), primary = true) {
            if (draft.pin.isNotBlank() || previous?.pinned == true) confirmTrust = true
            else store.saveProfile(draft.name, draft.url, draft.pin, draft.certificate, false)
        }
        state.selected?.let {
            Action("移除当前服务器与本地令牌", enabled = !state.busy) { confirmDelete = true }
        }
        Action("收起高级配置") { draft.expanded = false }
    }
    OverlayDialog(show = confirmTrust, title = "核对服务器信任", onDismissRequest = { confirmTrust = false }) {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SelectableValue("服务器", draft.url)
            previous?.takeIf { it.pinned }?.let { SelectableValue("原指纹", it.fingerprint) }
            if (draft.pin.isNotBlank()) {
                SelectableValue("待信任指纹", draft.pin)
                Hint("请与服务器部署工具输出的叶证书 SHA-256 逐项核对。账号密码将在 TLS 验证通过后发送。")
            } else Hint("你正在移除证书钉扎，后续连接将使用公共 CA 与主机名验证。")
            Hint("更改证书或指纹会清除原令牌，需要重新登录。")
            Action("已核对，保存信任配置", primary = true) {
                confirmTrust = false
                store.saveProfile(draft.name, draft.url, draft.pin, draft.certificate, true)
            }
            Action("取消") { confirmTrust = false }
        }
    }
    OverlayDialog(show = confirmDelete, title = "移除当前服务器？", onDismissRequest = { confirmDelete = false }) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Hint("移除 ${state.selected?.name.orEmpty()} 的本地配置和令牌。需要撤销服务器会话时，请先退出账号。")
            Action("移除", primary = true) { confirmDelete = false; store.removeSelected() }
            Action("取消") { confirmDelete = false }
        }
    }
}
