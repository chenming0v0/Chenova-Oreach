// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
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
internal fun AddServerContent(model: DesktopModel, m: AddServerModal) {
    val clipboard = LocalClipboardManager.current
    StepDots(m.step)
    when (m.step) {
        1 -> {
            DialogTitle("添加服务器")
            DialogDesc("粘贴服务器地址和证书指纹，或手动填写", 10.dp)
            DialogField("服务器地址", m.url, { m.url = it; m.trusted = false }, "https://")
            DialogField("证书指纹（SHA-256）", m.fp, { m.fp = it; m.trusted = false }, "64 位十六进制", mono = true)
            DialogField("证书 PEM（自签证书可选）", m.certificate, { m.certificate = it; m.trusted = false }, "-----BEGIN CERTIFICATE-----", mono = true)
            BtnRow {
                DSecondaryButton("粘贴凭证", Modifier.weight(1f)) {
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
                        if (m.name.isBlank()) m.name = model.hostOf(url)
                    }, onFailure = { m.error = "请填写有效的 HTTPS 地址与 64 位 SHA-256 指纹" })
                }
            }
        }
        2 -> {
            DialogTitle("核对证书指纹")
            DialogDesc("请与服务器输出逐段核对，一致才信任。")
            Box(Modifier.padding(horizontal = 24.dp)) { DFingerprint(m.fp) }
            DialogRow("地址", m.url)
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp).clickable { m.trusted = !m.trusted }, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DCheck(m.trusted)
                DTxt("我已核对指纹", size = 14.sp)
            }
            BtnRow {
                DSecondaryButton("返回", Modifier.weight(1f)) { m.step = 1; m.trusted = false }
                DPrimaryButton("信任并继续", Modifier.weight(1f), enabled = m.trusted) { m.step = 3; m.error = null }
            }
        }
        else -> {
            DialogTitle("登录 ${model.hostOf(m.url)}")
            DialogDesc("账号保存在这台服务器上")
            DialogField("服务器备注", m.name, { m.name = it }, "服务器名称")
            DialogField("账号", m.username, { m.username = it }, "用户名")
            DialogField("密码", m.pwd, { m.pwd = it }, "密码", password = true)
            if (m.savedProfileId != null) DialogDesc("配置已保存，可修正账号密码后重试", 0.dp)
            BtnRow {
                DSecondaryButton("返回", Modifier.weight(1f), enabled = !m.busy) { m.step = 2; m.error = null }
                DPrimaryButton(if (m.busy) "登录中…" else "登录", Modifier.weight(1f), enabled = !m.busy) {
                    if (m.name.isBlank() || m.username.isBlank() || m.pwd.isBlank()) m.error = "请填写服务器备注、账号和密码"
                    else {
                        val username = m.username.trim()
                        val password = m.pwd
                        model.submit(m, UiAction.SaveProfile(m.name.trim(), m.url, m.fp, m.certificate, m.trusted, m.savedProfileId)) {
                        // 完成回调读取运行时保存后的档案，不能猜本地ID或读取旧投影。
                        val profile = model.actions?.state?.value?.account?.selected
                        if (profile == null || profile.url != m.url || profile.source != IdentitySource.SelfHosted) m.error = "保存结果已变化，请重新确认服务器"
                        else {
                            m.savedProfileId = profile.id
                            model.submit(m, UiAction.Login(profile.id, username, password)) { model.completeLogin(m) }
                        }
                        }
                    }
                }
            }
            m.savedProfileId?.let { profileId ->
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
internal fun ServerDetailContent(model: DesktopModel, m: ServerDetailModal) {
    val s = model.serverOf(m.serverId)
    if (s == null) {
        DialogTitle("服务器已移除")
        BtnRow { DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() } }
        return
    }
    DialogTitle(s.name)
    DialogDesc("自有服务器 · ${if (s.loggedIn) "已登录" else "未登录"}")
    CopyValue(model, "地址", s.url)
    ServerStatus(model, s.id)
    Box(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) { DFingerprint(s.fp) }
    DialogRow("官方转交", "当前尚未接入")
    if (!s.loggedIn) {
        DialogField("账号", m.username, { m.username = it }, "用户名")
        DialogField("密码", m.password, { m.password = it }, "密码", password = true)
        BtnRow { DPrimaryButton("登录这台服务器", Modifier.weight(1f), enabled = !m.busy) {
            if (m.username.isBlank() || m.password.isBlank()) m.error = "请填写账号和密码"
            else model.submit(m, UiAction.Login(s.id, m.username.trim(), m.password)) { m.password = "" }
        } }
        Box(Modifier.fillMaxWidth().padding(top = 10.dp), contentAlignment = Alignment.Center) {
            DTxt("没有账号？注册", color = OreachTheme.colors.primary, size = 13.sp,
                modifier = Modifier.clickable { model.openModal(RegistrationAccountModal(s.id)) })
        }
    } else {
        BtnRow {
            DSecondaryButton("测服务器延迟", Modifier.weight(1f), enabled = !m.busy) { model.submit(m, UiAction.MeasureServer(s.id)) }
            DSecondaryButton("退出登录", Modifier.weight(1f), enabled = !m.busy) { model.submit(m, UiAction.Logout(s.id)) }
        }
    }
    if (m.removing) DialogDesc("确认移除 ${s.name} 的配置及登录信息？", 0.dp)
    BtnRow {
        DSecondaryButton(if (m.removing) "确认删除" else "删除服务器", Modifier.weight(1f), enabled = !m.busy) {
            if (!m.removing) m.removing = true else model.submit(m, UiAction.RemoveProfile(s.id)) { model.dismiss(m) }
        }
        DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() }
    }
}
