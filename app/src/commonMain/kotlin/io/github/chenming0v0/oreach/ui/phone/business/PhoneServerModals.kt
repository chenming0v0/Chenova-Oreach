// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

@Composable
internal fun AddServerModal(state: PhoneUiState, modal: PhoneModal.AddServer) {
    val clipboard = LocalClipboardManager.current
    val colors = OreachTheme.colors
    var advanced by remember(modal) { mutableStateOf(false) }
    DisposableEffect(modal) { onDispose { modal.pwd = "" } }
    BusinessDialog(onDismiss = state::pop) {
        DialogSteps(modal.step)
        val title = when (modal.step) { 1 -> if (modal.existingProfileId == null) "添加服务器" else "编辑服务器"; 2 -> if (modal.fp.isBlank()) "确认服务器证书" else "核对证书指纹"; else -> "登录 ${state.hostOf(modal.url)}" }
        val options: (@Composable () -> Unit)? = if (modal.step == 1) {
            { PhoneIconButton(if (advanced) "chev-u" else "more", size = 28.dp, iconSize = 17.dp,
                label = if (advanced) "收起高级选项" else "高级选项") { advanced = !advanced } }
        } else null
        DialogTitle(title, compact = options != null, accessory = options)
        DialogDesc(when (modal.step) {
            1 -> "在服务器上运行部署 TUI，把它输出的两项凭证（地址和证书指纹）粘贴到这里"
            2 -> if (modal.fp.isBlank()) "此连接使用公共 CA 验证证书。" else "请与 TUI 输出逐段核对，一致才信任。"
            else -> "账号在这台自有服务器上验证，登录请求不经过官方后端"
        })
        DialogBody {
            when (modal.step) {
                1 -> {
                    FieldBlock("服务器地址") { PhoneTextField(modal.url, { modal.url = it }, "https://") }
                    FieldBlock("证书指纹（SHA-256）") { PhoneTextField(modal.fp, { modal.fp = it }, "64 位十六进制", mono = true) }
                    if (advanced) {
                        FieldBlock("服务器名称") { PhoneTextField(modal.name, { modal.name = it }, "默认使用主机名") }
                        FieldBlock("证书 PEM（可选）") { PhoneTextField(modal.certificate, { modal.certificate = it }, "自签证书 PEM 内容", mono = true) }
                    }
                }
                2 -> {
                    if (modal.fp.isNotBlank()) FingerprintBox(state.fpGroups(modal.fp)) else DialogRow("证书验证", "使用系统受信任证书")
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
                        PhoneIcon("shield", 18.dp, colors.onSurface2)
                        PText(state.hostOf(modal.url), PhoneType.bodyTight, colors.onSurface2)
                    }
                }
                else -> {
                    FieldBlock("账号") { PhoneTextField(modal.username, { if (!modal.pending) modal.username = it }, "服务器账号，与实例名称分开") }
                    FieldBlock("密码") { PhoneTextField(modal.pwd, { if (!modal.pending) modal.pwd = it }, "账号密码", password = true) }
                    Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
                        DialogLink("注册账号") { modal.savedProfileId?.let { state.push(PhoneModal.RegisterAccount(it)) } }
                    }
                }
            }
            val saved = state.snapshot.account.profiles.firstOrNull { it.id == modal.savedProfileId }
            if (modal.step == 3 && saved != null && state.snapshot.account.needsPinReview(saved, modal.error)) PinReview(state, saved)
            else ModalStatus(state, modal)
        }
        DialogButtons {
            PhoneButton(if (modal.step == 1) "粘贴凭证" else if (modal.step == 2) "返回" else "稍后登录", Modifier.weight(1f), primary = false,
                enabled = !modal.pending, leadingIcon = "paste".takeIf { modal.step == 1 }) {
                when (modal.step) {
                    1 -> importPhoneServer(modal, clipboard.getText()?.text)
                    2 -> { modal.step = 1; modal.error = null }
                    else -> { state.pop(); state.toast("服务器配置已保存") }
                }
            }
            PhoneButton(when (modal.step) { 1 -> "下一步"; 2 -> "信任并保存"; else -> "登录" }, Modifier.weight(1f), enabled = !modal.pending) {
                when (modal.step) {
                    1 -> {
                        val parsed = runCatching { normalizeOrigin(modal.url) to normalizeFingerprint(modal.fp) }.getOrNull()
                        if (parsed == null) modal.error = "请填写有效 HTTPS 地址和 64 位十六进制指纹"
                        else {
                            val (origin, pin) = parsed
                            val previous = state.snapshot.account.profiles.firstOrNull { profile ->
                                modal.existingProfileId?.let { profile.id == it } ?: (profile.url == origin)
                            }
                            if (pin.isBlank() && (previous?.pinned == true || modal.certificate.isNotBlank())) {
                                modal.error = "请填写部署 TUI 输出的 SHA-256 指纹"
                            } else {
                                modal.url = origin; modal.fp = pin; modal.step = 2; modal.error = null
                                modal.name = modal.name.trim().ifBlank { previous?.name ?: defaultServerName(origin) }
                            }
                        }
                    }
                    2 -> state.submit(modal, UiAction.SaveProfile(modal.name.trim(), modal.url, modal.fp, modal.certificate,
                        trustConfirmed = modal.fp.isNotBlank(), existingProfileId = modal.existingProfileId)) {
                        val profile = state.snapshot.account.selected?.takeIf {
                            it.url == modal.url && it.source == IdentitySource.SelfHosted && it.fingerprint == modal.fp
                        }
                        if (profile == null) modal.error = "未取得保存后的服务器配置"
                        else { modal.savedProfileId = profile.id; modal.existingProfileId = profile.id; modal.step = 3 }
                    }
                    else -> {
                        val id = modal.savedProfileId
                        if (id == null) modal.error = "请先保存服务器配置"
                        else if (modal.username.isBlank() || modal.pwd.isBlank()) modal.error = "请填写账号和密码"
                        else state.submit(modal, UiAction.Login(id, modal.username.trim(), modal.pwd)) {
                            if (state.snapshot.orderedIdentities().any { it.id == id }) { state.finishLogin(modal); state.toast("已登录 ${modal.name}") }
                            else modal.error = "账号尚未登录，请检查服务器状态"
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ServerDetailModal(state: PhoneUiState, modal: PhoneModal.ServerDetail) {
    val profile = state.snapshot.account.profiles.firstOrNull { it.id == modal.id }
    val server = state.servers.firstOrNull { it.id == modal.id }
    val colors = OreachTheme.colors
    var advanced by remember(modal) { mutableStateOf(false) }
    var remove by remember(modal) { mutableStateOf(false) }
    val pinReview = profile != null && state.snapshot.account.needsPinReview(profile, modal.error)
    BusinessDialog(onDismiss = state::pop) {
        DialogTitle(profile?.name ?: "服务器配置已移除")
        DialogDesc("自有服务器 · " + (if (server?.relay == true) "打洞 + 中继" else "中继能力未确认") + if (server?.loggedIn == true) "" else " · 未登录")
        DialogBody {
            if (profile != null) {
                DialogRow("地址", profile.url)
                DialogRow("延迟", state.snapshot.phoneServerLatency(profile.id))
                DialogRow("证书指纹", state.fpGroups(profile.fingerprint).joinToString(" ").ifEmpty { "公共 CA 证书" }, mono = true)
                DialogRow("官方转交", "处理官方转交的穿透请求",
                    description = "开启后，只登录官方账号的伙伴也能连过来；此功能暂不可用。")
                if (pinReview) PinReview(state, profile)
                else PhoneRow(
                    title = if (advanced) "收起其他操作" else "其他操作",
                    onClick = { advanced = !advanced },
                    contentStart = 24.dp,
                    contentEnd = 24.dp,
                ) {
                    PhoneIcon(if (advanced) "chev-u" else "chev-d", 18.dp, colors.onSurface3, 2f)
                }
                if (advanced) {
                    PhoneRow("编辑地址与信任", onClick = {
                        state.push(PhoneModal.AddServer().apply {
                            existingProfileId = profile.id; name = profile.name; url = profile.url
                            fp = profile.fingerprint; certificate = profile.certificatePem
                        })
                    }) { ChevronRight() }
                    PhoneRow("测量到服务器", onClick = { state.submit(modal, UiAction.MeasureServer(profile.id)) }) {}
                    if (server?.loggedIn == true) PhoneRow("退出登录", enabled = !modal.pending, onClick = {
                        state.submit(modal, UiAction.Logout(profile.id)) { state.toast(state.snapshot.account.message ?: "已退出 ${profile.name}") }
                    }) {}
                }
            }
            if (remove) Footnote("确认移除服务器配置与本机登录信息？")
            if (!pinReview) {
                ModalStatus(state, modal)
                ErrorText(state.snapshot.account.servers[modal.id]?.notice?.message ?: state.snapshot.account.controls[modal.id]?.notice?.message)
            }
        }
        if (profile != null && server?.loggedIn != true) DialogButtons {
            PhoneButton("登录这台服务器", Modifier.weight(1f), enabled = !modal.pending) {
                state.push(PhoneModal.LoginServer(profile.id))
            }
        }
        DialogButtons {
            if (profile != null) PhoneButton(if (remove) "确认删除" else "删除服务器", Modifier.weight(1f), primary = false, enabled = !modal.pending,
                background = colors.poor.copy(alpha = 0.14f), textColor = colors.poor) {
                if (!remove) remove = true else state.submit(modal, UiAction.RemoveProfile(profile.id)) {
                    if (state.snapshot.account.profiles.none { it.id == profile.id }) {
                        state.pop(); state.toast(state.snapshot.account.message ?: "已删除 ${profile.name}")
                    } else modal.error = "服务器尚未移除，请重试"
                }
            }
            PhoneButton("关闭", Modifier.weight(1f), primary = false, onClick = state::pop)
        }
    }
}

@Composable
internal fun PinReview(state: PhoneUiState, profile: ServerProfile) {
    ErrorText("服务器证书验证失败，请与部署 TUI 重新核对指纹。")
    Box(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
        DialogLink("重新核对证书") {
            state.push(PhoneModal.AddServer().apply { existingProfileId = profile.id; name = profile.name; url = profile.url })
        }
    }
}
