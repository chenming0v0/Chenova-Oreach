// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*

@Composable
internal fun AddServerModal(state: PhoneUiState, modal: PhoneModal.AddServer) {
    val clipboard = LocalClipboardManager.current
    DisposableEffect(modal) { onDispose { modal.pwd = "" } }
    BusinessDialog(onDismiss = state::pop) {
        DialogSteps(modal.step)
        DialogTitle(when (modal.step) { 1 -> if (modal.existingProfileId == null) "添加服务器" else "编辑服务器"; 2 -> "核对证书指纹"; else -> "登录 ${modal.name}" })
        DialogDesc(when (modal.step) { 1 -> "粘贴部署端的服务器凭证，或分别填写 HTTPS 地址和指纹。"; 2 -> "请与部署端逐段核对，一致才信任。"; else -> "配置已保存，请使用这台服务器上的账号登录。" })
        DialogBody {
            when (modal.step) {
                1 -> {
                    FieldBlock("服务器名称") { PhoneTextField(modal.name, { modal.name = it }, "服务器/实例名称") }
                    FieldBlock("服务器地址") { PhoneTextField(modal.url, { modal.url = it }, "https://") }
                    FieldBlock("证书指纹（SHA-256）") { PhoneTextField(modal.fp, { modal.fp = it }, "自签证书必须核对指纹", mono = true) }
                    FieldBlock("证书 PEM（可选）") { PhoneTextField(modal.certificate, { modal.certificate = it }, "自签证书 PEM 内容", mono = true) }
                    Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp), contentAlignment = Alignment.CenterStart) {
                        DialogLink("粘贴证书 PEM") { modal.certificate = clipboard.getText()?.text.orEmpty() }
                    }
                }
                2 -> {
                    if (modal.fp.isNotBlank()) FingerprintBox(state.fpGroups(modal.fp)) else DialogRow("证书验证", "使用系统受信任证书")
                    DialogRow("地址", modal.url)
                    DialogRow("名称", modal.name)
                }
                else -> {
                    FieldBlock("账号") { PhoneTextField(modal.username, { if (!modal.pending) modal.username = it }, "服务器账号，与实例名称分开") }
                    FieldBlock("密码") { PhoneTextField(modal.pwd, { if (!modal.pending) modal.pwd = it }, "账号密码", password = true) }
                    Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
                        DialogLink("注册账号") { modal.savedProfileId?.let { state.push(PhoneModal.RegisterAccount(it)) } }
                    }
                }
            }
            ModalStatus(state, modal)
        }
        DialogButtons {
            PhoneButton(if (modal.step == 1) "粘贴凭证" else if (modal.step == 2) "返回" else "稍后登录", Modifier.weight(1f), primary = false, enabled = !modal.pending) {
                when (modal.step) {
                    1 -> importPhoneServer(modal, clipboard.getText()?.text)
                    2 -> { modal.step = 1; modal.error = null }
                    else -> state.pop()
                }
            }
            PhoneButton(when (modal.step) { 1 -> "下一步"; 2 -> "信任并保存"; else -> "登录" }, Modifier.weight(1f), enabled = !modal.pending) {
                when (modal.step) {
                    1 -> {
                        val parsed = runCatching { normalizeOrigin(modal.url) to normalizeFingerprint(modal.fp) }.getOrNull()
                        if (parsed == null) modal.error = "请填写有效 HTTPS 地址和 64 位十六进制指纹"
                        else if (modal.name.isBlank()) modal.error = "请填写服务器名称"
                        else { modal.url = parsed.first; modal.fp = parsed.second; modal.step = 2; modal.error = null }
                    }
                    2 -> state.submit(modal, UiAction.SaveProfile(modal.name.trim(), modal.url, modal.fp, modal.certificate,
                        trustConfirmed = true, existingProfileId = modal.existingProfileId)) {
                        val profile = state.snapshot.account.selected?.takeIf { it.url == modal.url && it.source == IdentitySource.SelfHosted }
                        if (profile == null) modal.error = "未取得保存后的服务器配置"
                        else { modal.savedProfileId = profile.id; modal.existingProfileId = profile.id; modal.step = 3 }
                    }
                    else -> {
                        val id = modal.savedProfileId
                        if (id == null) modal.error = "请先保存服务器配置"
                        else if (modal.username.isBlank() || modal.pwd.isBlank()) modal.error = "请填写账号和密码"
                        else state.submit(modal, UiAction.Login(id, modal.username.trim(), modal.pwd)) {
                            if (state.snapshot.orderedIdentities().any { it.id == id }) state.finishLogin(modal)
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
    val clipboard = LocalClipboardManager.current
    BusinessDialog(onDismiss = state::pop) {
        DialogTitle(profile?.name ?: "服务器配置已移除")
        DialogDesc(if (server?.loggedIn == true) "自有服务器 · 已登录" else "自有服务器 · 未登录")
        DialogBody {
            if (profile != null) {
                DialogRow("地址", profile.url, end = { PhoneIconButton("copy") { clipboard.setText(AnnotatedString(profile.url)); state.toast("地址已复制") } })
                DialogRow("延迟", state.snapshot.phoneServerLatency(profile.id))
                DialogRow("证书指纹", profile.fingerprint.ifEmpty { "系统受信任证书" }, mono = true)
                DialogRow("中继能力", when (state.snapshot.account.servers[profile.id]?.relaySupported) { true -> "服务器支持中继"; false -> "服务器未提供中继"; null -> "尚未取得能力" })
                PhoneRow("接受官方转交", sub = "当前服务未提供转交配置接口", onClick = { state.perform(UiAction.Unsupported("官方转交配置")) }) { }
                PhoneRow("编辑地址与信任", onClick = {
                    state.push(PhoneModal.AddServer().apply {
                        existingProfileId = profile.id; name = profile.name; url = profile.url
                        fp = profile.fingerprint; certificate = profile.certificatePem
                    })
                }) { ChevronRight() }
                PhoneRow("测量到服务器", onClick = { state.submit(modal, UiAction.MeasureServer(profile.id)) }) { }
                PhoneRow("查看候选线路", sub = "先在设备页选择目标", onClick = { state.push(PhoneModal.RoutePick()) }) { ChevronRight() }
            }
            ModalStatus(state, modal)
            ErrorText(state.snapshot.account.servers[modal.id]?.notice?.message ?: state.snapshot.account.controls[modal.id]?.notice?.message)
        }
        if (profile != null) DialogButtons {
            PhoneButton(if (server?.loggedIn == true) "退出登录" else "登录", Modifier.weight(1f), enabled = !modal.pending) {
                if (server?.loggedIn == true) state.submit(modal, UiAction.Logout(profile.id))
                else state.push(PhoneModal.LoginServer(profile.id))
            }
            if (server?.loggedIn != true) PhoneButton("注册", Modifier.weight(1f), primary = false, enabled = !modal.pending) {
                state.push(PhoneModal.LoginServer(profile.id))
                state.push(PhoneModal.RegisterAccount(profile.id))
            }
            PhoneButton("删除服务器", Modifier.weight(1f), primary = false, enabled = !modal.pending) {
                state.submit(modal, UiAction.RemoveProfile(profile.id)) {
                    if (state.snapshot.account.profiles.none { it.id == profile.id }) state.pop()
                    else modal.error = "服务器尚未移除，请重试"
                }
            }
        }
        DialogButtons { PhoneButton("关闭", Modifier.weight(1f), primary = false, onClick = state::pop) }
    }
}
