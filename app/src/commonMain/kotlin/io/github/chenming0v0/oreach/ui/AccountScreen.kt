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
import io.github.chenming0v0.oreach.domain.IdentitySource
import io.github.chenming0v0.oreach.domain.normalizeOrigin
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayDialog

internal class ProfileDraft {
    var editingProfileId by mutableStateOf<String?>(null)
    var name by mutableStateOf("")
    var url by mutableStateOf("")
    var pin by mutableStateOf("")
    var certificate by mutableStateOf("")
    var expanded by mutableStateOf(false)
    fun edit(profile: ServerProfile) {
        editingProfileId = profile.id
        name = profile.name; url = profile.url; pin = profile.fingerprint
        certificate = profile.certificatePem; expanded = true
    }
    fun clear() { editingProfileId = null; name = ""; url = ""; pin = ""; certificate = ""; expanded = true }
}

@Composable
internal fun AccountScreen(state: AccountState, store: AccountStore, draft: ProfileDraft, backendAvailable: Boolean) {
    Section("官方 CF 服务") {
        val official = state.profiles.firstOrNull { it.source == IdentitySource.Official }
        if (official == null) Hint("官方服务地址尚未发布 · 未登录。公益服务不提供中继。")
        else Action(official.name, enabled = !state.busy) { store.select(official) }
    }
    Section("自建 HTTPS 服务") {
        Hint("每个服务器拥有独立登录凭据，可同时保留多个登录身份。")
        if (state.profiles.isEmpty()) Hint("添加自己的服务器，或使用远程协助中的邀请直连。")
        state.profiles.filter { it.source == IdentitySource.SelfHosted }.forEach { profile ->
            val identity = state.identities.firstOrNull { it.id == profile.id }
            Action((if (profile.id == state.selectedId) "✓  " else "") + profile.name, enabled = !state.busy) { store.select(profile) }
            Hint(if (identity?.validAt(state.now) == true) "已登录 · ${identity.username}" else if (identity != null) "未登录 · ${identity.status.label}" else if (profile.id in state.storedProfileIds) "未登录 · 令牌待验证" else "未登录")
        }
        state.selected?.let { profile ->
            SelectableValue("当前服务器", profile.url)
            Hint(if (profile.pinned) "信任模式：已确认的叶证书 SHA-256 指纹" else "信任模式：公共 CA 与主机名验证")
            if (profile.pinned) SelectableValue("当前受信指纹", profile.fingerprint)
        }
        Action("高级 · 添加服务器", enabled = !state.busy) { draft.clear() }
        state.selected?.takeIf { it.source != IdentitySource.Official }?.let { profile ->
            Action("编辑当前服务器", enabled = !state.busy) { draft.edit(profile) }
        }
    }
    if (draft.expanded) ProfileEditor(state, store, draft)
    Section("本机设备注册") {
        var deviceName by remember(state.localDevice) { mutableStateOf(state.localDevice?.name.orEmpty()) }
        var platform by remember(state.localDevice) { mutableStateOf(state.localDevice?.platform.orEmpty()) }
        Input("本机名称", deviceName, { deviceName = it }, enabled = !state.busy)
        Hint("选择这台设备的实际系统，注册后伙伴会看到此名称。")
        Action((if (platform == "windows") "✓ " else "") + "Windows", enabled = !state.busy) { platform = "windows" }
        Action((if (platform == "android") "✓ " else "") + "Android", enabled = !state.busy) { platform = "android" }
        Action("保存本机注册信息", enabled = !state.busy && deviceName.isNotBlank() && platform.isNotBlank()) { store.configureDevice(deviceName, platform) }
        state.selectedId?.let { id ->
            if (id in state.pausedProfileIds) Hint("本机注册已撤销。需要恢复时，点击下方「验证账号并注册 / 刷新设备」。")
            state.controls[id]?.let { profile ->
                SelectableValue("已注册设备 ID", profile.deviceId)
                Hint("当前注册来源：${profile.source.label} · ${profile.origin}")
                Hint("新名称和系统信息将在下次注册时使用。")
            }
            state.servers[id]?.notice?.let { Hint("${it.message}（${it.code}）") }
        }
    }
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
                    username.isNotBlank() && password.isNotEmpty() && state.localDevice != null, primary = true) {
                    store.login(username, password)
                    password = ""
                }
            }
            if (state.hasStoredToken) {
                Action("验证账号并注册 / 刷新设备", enabled = backendAvailable && !state.busy) { store.verifyAccount() }
                Action("退出并清除本地凭据", enabled = !state.busy) { password = ""; store.logout() }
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
    val previous = state.profiles.firstOrNull { it.id == draft.editingProfileId }
        ?: state.profiles.firstOrNull { it.url == origin }
    Section("高级服务器配置") {
        Input("显示名称", draft.name, { draft.name = it }, enabled = !state.busy)
        Input("HTTPS 地址（只填域名 / IP 与端口）", draft.url, { draft.url = it }, enabled = !state.busy)
        Hint("有效 CA 证书可留空以下两项。自签名服务器需从部署工具取得证书和指纹，核对后保存。")
        Input("叶证书 SHA-256 指纹（64 位十六进制）", draft.pin, { draft.pin = it }, enabled = !state.busy, multiline = true)
        Input("PEM 证书（自签名时按引擎要求提供）", draft.certificate, { draft.certificate = it }, enabled = !state.busy, multiline = true)
        Action("保存服务器", enabled = !state.busy && draft.url.isNotBlank() && draft.name.isNotBlank(), primary = true) {
            if (draft.pin.isNotBlank() || previous?.pinned == true) confirmTrust = true
            else store.saveProfile(draft.name, draft.url, draft.pin, draft.certificate, false, draft.editingProfileId)
        }
        state.selected?.takeIf { it.source != IdentitySource.Official }?.let {
            Action("移除当前服务器与账号凭据", enabled = !state.busy) { confirmDelete = true }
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
            Hint("更改服务器地址、证书或指纹会清除原凭据，需要重新登录。")
            Action("已核对，保存信任配置", primary = true) {
                confirmTrust = false
                store.saveProfile(draft.name, draft.url, draft.pin, draft.certificate, true, draft.editingProfileId)
            }
            Action("取消") { confirmTrust = false }
        }
    }
    OverlayDialog(show = confirmDelete, title = "移除当前服务器？", onDismissRequest = { confirmDelete = false }) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Hint("移除 ${state.selected?.name.orEmpty()} 的本地配置、令牌和密码。同时撤销此配置的本机注册与会话。")
            Action("移除", primary = true) { confirmDelete = false; store.removeSelected() }
            Action("取消") { confirmDelete = false }
        }
    }
}
