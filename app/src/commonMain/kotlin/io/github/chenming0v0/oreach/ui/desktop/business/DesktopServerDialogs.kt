// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

@Composable
internal fun CopyValue(model: DesktopModel, label: String, value: String) {
    val clipboard = LocalClipboardManager.current
    DialogRow(label, value.ifEmpty { "暂无" })
    if (value.isNotBlank()) Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp)) {
        DTxt("复制$label", color = OreachTheme.colors.primary, size = 13.sp, modifier = Modifier.clickable {
            runCatching { clipboard.setText(AnnotatedString(value)) }
                .onSuccess { model.showToast("已复制$label") }
                .onFailure { model.showToast("剪贴板写入失败") }
        })
    }
}

@Composable
internal fun ColumnScope.AddServerContent(model: DesktopModel, m: AddServerModal) {
    val clipboard = LocalClipboardManager.current
    val colors = OreachTheme.colors
    var advanced by remember(m) { mutableStateOf(false) }
    val saved = model.snapshot.account.profiles.firstOrNull { it.id == m.savedProfileId }
    val savedDraft = saved?.takeIf { it.url == m.url && it.fingerprint == m.fp && it.certificatePem.trim() == m.certificate.trim() }
    StepDots(m.step)
    when (m.step) {
        1 -> {
            DialogTitle(if (saved == null) "添加服务器" else "编辑服务器") {
                DIconButton(if (advanced) "chev-u" else "more", size = 28.dp, iconSize = 17.dp,
                    label = if (advanced) "收起高级选项" else "高级选项", onClick = { advanced = !advanced })
            }
            DialogDesc("在服务器上运行部署 TUI，把它输出的两项凭证（地址和证书指纹）粘贴到这里")
            DDialogBody {
                DialogField("服务器地址", m.url, { m.url = it; m.trusted = false }, "https://")
                DialogField("证书指纹（SHA-256）", m.fp, { m.fp = it; m.trusted = false }, "64 位十六进制", mono = true)
                if (advanced) DialogField("证书 PEM（自签证书可选）", m.certificate, { m.certificate = it; m.trusted = false }, "-----BEGIN CERTIFICATE-----", mono = true)
                ErrText(m.error)
            }
            BtnRow {
                DSecondaryButton("粘贴凭证", Modifier.weight(1f), leadingIcon = "paste") {
                    runCatching { parseDesktopCredential(clipboard.getText()?.text.orEmpty()) }.fold(
                        onSuccess = { m.url = it.url; m.fp = it.fingerprint; m.certificate = it.certificate; m.trusted = false; m.error = null },
                        onFailure = { m.error = "剪贴板中没有有效的 HTTPS 地址与 SHA-256 指纹" })
                }
                DPrimaryButton("下一步", Modifier.weight(1f)) {
                    runCatching {
                        val url = normalizeOrigin(m.url)
                        val fp = normalizeFingerprint(m.fp)
                        if (fp.isEmpty()) throw InputFailure("fingerprint")
                        url to fp
                    }.fold(onSuccess = { (url, fp) ->
                        m.url = url; m.fp = fp; m.trusted = false; m.error = null; m.step = 2
                        if (m.name.isBlank()) m.name = model.snapshot.account.profiles.firstOrNull { it.url == url }?.name
                            ?: defaultServerName(url)
                    }, onFailure = { m.error = "请填写有效的 HTTPS 地址与 64 位 SHA-256 指纹" })
                }
            }
        }
        2 -> {
            DialogTitle("核对证书指纹")
            DialogDesc("请与 TUI 输出逐段核对，一致才信任。")
            DDialogBody {
                Box(Modifier.padding(horizontal = 24.dp)) { DFingerprint(m.fp) }
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
                    DIcon("shield", 18.dp, colors.onSurface2, 1.8f)
                    DTxt(model.hostOf(m.url), color = colors.onSurface2, size = 14.sp)
                }
                ErrText(m.error)
            }
            BtnRow {
                DSecondaryButton("返回", Modifier.weight(1f)) { m.step = 1; m.trusted = false; m.error = null }
                DPrimaryButton("信任并继续", Modifier.weight(1f)) { m.trusted = true; m.step = 3; m.error = null }
            }
        }
        else -> {
            DialogTitle("登录 ${model.hostOf(m.url)}") {
                DIconButton(if (advanced) "chev-u" else "more", size = 28.dp, iconSize = 17.dp,
                    label = if (advanced) "收起高级选项" else "高级选项", onClick = { advanced = !advanced })
            }
            DialogDesc("账号在这台自有服务器上验证，登录请求不经过官方后端")
            DDialogBody {
                DialogField("账号", m.username, { if (!m.busy) m.username = it }, "用户名")
                DialogField("密码", m.pwd, { if (!m.busy) m.pwd = it }, "密码", password = true)
                if (advanced) DialogField("服务器备注", m.name, { if (!m.busy) m.name = it }, "默认使用主机名")
                if (savedDraft != null && model.snapshot.account.needsPinReview(savedDraft, m.error)) DesktopPinReview(model, savedDraft)
                else ErrText(m.error)
            }
            BtnRow {
                DSecondaryButton("返回", Modifier.weight(1f), enabled = !m.busy) { m.step = 2; m.error = null; m.pwd = ""; m.trusted = false }
                DPrimaryButton(if (m.busy) "登录中…" else "登录", Modifier.weight(1f), enabled = !m.busy) {
                    if (!m.trusted) m.error = "请先核对并确认服务器证书指纹"
                    else if (m.username.isBlank() || m.pwd.isBlank()) m.error = "请填写账号和密码"
                    else {
                        val username = m.username.trim()
                        val password = m.pwd
                        val name = m.name.trim().ifBlank { defaultServerName(m.url) }
                        model.submit(m, UiAction.SaveProfile(name, m.url, m.fp, m.certificate, m.trusted, m.savedProfileId)) {
                        // 完成回调读取运行时保存后的档案，不能猜本地ID或读取旧投影。
                        val profile = model.actions?.state?.value?.account?.selected
                        if (profile == null || profile.url != m.url || profile.fingerprint != m.fp || profile.source != IdentitySource.SelfHosted) m.error = "保存结果已变化，请重新确认服务器"
                        else {
                            m.savedProfileId = profile.id
                            model.submit(m, UiAction.Login(profile.id, username, password)) {
                                if (model.snapshot.orderedIdentities().any { it.id == profile.id }) {
                                    model.completeLogin(m); model.showToast("已登录 ${profile.name}")
                                } else m.error = "账号尚未登录，请检查服务器状态"
                            }
                        }
                        }
                    }
                }
            }
            savedDraft?.id?.let { profileId ->
                Box(Modifier.fillMaxWidth().padding(top = 10.dp), contentAlignment = Alignment.Center) {
                    DTxt("没有账号？注册", color = OreachTheme.colors.primary, size = 13.sp,
                        modifier = Modifier.clickable { model.openModal(RegistrationAccountModal(profileId)) })
                }
            }
        }
    }
}

@Composable
internal fun ServerStatus(model: DesktopModel, profileId: String) {
    val state = model.snapshot
    val server = state.account.servers[profileId]
    DialogRow("HTTPS", server?.latency?.let { "${it.target.label} · ${it.label(state.nowMillis)}" } ?: "待测速")
    ErrText(server?.notice?.message ?: state.account.controls[profileId]?.notice?.message)
}

@Composable
internal fun ColumnScope.ServerDetailContent(model: DesktopModel, m: ServerDetailModal) {
    val s = model.serverOf(m.serverId)
    if (s == null) {
        DialogTitle("服务器已移除")
        m.error?.let { reason -> DDialogBody { ErrText(reason) } }
        BtnRow { DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() } }
        return
    }
    val profile = model.snapshot.account.profiles.firstOrNull { it.id == s.id }
    val pinReview = profile != null && model.snapshot.account.needsPinReview(profile, m.error)
    var advanced by remember(m) { mutableStateOf(false) }
    DialogTitle(s.name)
    DialogDesc("自有服务器 · " + (if (s.relay) "打洞 + 中继" else "中继能力未确认") + if (s.loggedIn) "" else " · 未登录")
    DDialogBody {
        DialogRow("地址", s.url)
        if (!pinReview) ServerStatus(model, s.id)
        DialogRow("证书指纹", model.fpGroups(s.fp).joinToString(" ").ifEmpty { "公共 CA 证书" }, mono = s.fp.isNotEmpty())
        DialogRow("官方转交", "处理官方转交的穿透请求",
            description = "开启后，只登录官方账号的伙伴也能连过来；此功能暂不可用。")
        if (pinReview && profile != null) DesktopPinReview(model, profile)
        else ErrText(m.error)
        if (m.removing) DialogDesc("确认移除 ${s.name} 的配置及登录信息？", 0.dp)
        if (!s.loggedIn) {
            DialogField("账号", m.username, { if (!m.busy) m.username = it }, "用户名")
            DialogField("密码", m.password, { if (!m.busy) m.password = it }, "密码", password = true)
            DDialogLink("没有账号？注册") { model.openModal(RegistrationAccountModal(s.id)) }
        } else {
            DHoverBox(Modifier.fillMaxWidth(), onClick = { advanced = !advanced }) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DTxt(if (advanced) "收起其他操作" else "其他操作", Modifier.weight(1f), size = 15.sp)
                    DIcon(if (advanced) "chev-u" else "chev-d", 18.dp, OreachTheme.colors.onSurface3, 2f)
                }
            }
            if (advanced) {
                DDialogLink("测量到服务器") { model.submit(m, UiAction.MeasureServer(s.id)) }
                DDialogLink("退出登录") { model.submit(m, UiAction.Logout(s.id)) {
                    if (model.snapshot.orderedIdentities().none { it.id == s.id }) model.showToast(model.snapshot.account.message ?: "已退出 ${s.name}")
                } }
            }
        }
    }
    if (!s.loggedIn) {
        BtnRow { DPrimaryButton("登录这台服务器", Modifier.weight(1f), enabled = !m.busy) {
            if (m.username.isBlank() || m.password.isBlank()) m.error = "请填写账号和密码"
            else model.submit(m, UiAction.Login(s.id, m.username.trim(), m.password)) {
                m.password = ""
                if (model.snapshot.orderedIdentities().any { it.id == s.id }) model.showToast("已登录 ${s.name}")
                else m.error = "账号尚未登录，请检查服务器状态"
            }
        } }
    }
    BtnRow {
        DSecondaryButton(if (m.removing) "确认删除" else "删除服务器", Modifier.weight(1f), enabled = !m.busy, danger = true) {
            if (!m.removing) m.removing = true else model.submit(m, UiAction.RemoveProfile(s.id)) {
                if (model.snapshot.account.profiles.none { it.id == s.id }) {
                    model.dismiss(m); model.showToast(model.snapshot.account.message ?: "已删除 ${s.name}")
                } else m.error = "服务器尚未移除，请重试"
            }
        }
        DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() }
    }
}

@Composable
private fun DesktopPinReview(model: DesktopModel, profile: ServerProfile) {
    ErrText("服务器证书验证失败，请与部署 TUI 重新核对指纹。")
    DDialogLink("重新核对证书") {
        model.openModal(AddServerModal(url = profile.url, name = profile.name).apply { savedProfileId = profile.id })
    }
}
