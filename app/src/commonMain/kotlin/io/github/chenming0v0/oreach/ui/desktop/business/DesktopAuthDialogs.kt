// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

@Composable
internal fun LoginPickContent(model: DesktopModel) {
    val c = OreachTheme.colors
    DialogTitle("登录")
    DialogDesc("三种方式任选，也可以都登录。", 10.dp)
    MethodRow("srv", c.srcOfficial, "官方账号", "公益 HTTPS 控制面，不提供中继", GuideTargetIds.LOGIN_OFFICIAL) { model.openModal(LoginOfficialModal()) }
    MethodRow("srv", c.srcServer, "自己的服务器", "使用自己的账号和服务器", GuideTargetIds.LOGIN_SERVER) { model.openModal(AddServerModal()) }
    MethodRow("srv", c.srcTs, "Tailscale", "不用装客户端，不占系统 VPN", GuideTargetIds.LOGIN_TS) { model.openModal(LoginTsModal()) }
    BtnRow { DSecondaryButton("稍后再说", Modifier.weight(1f)) { model.closeModal() } }
}

@Composable
internal fun LoginOfficialContent(model: DesktopModel, m: LoginOfficialModal) {
    DialogTitle("登录官方服务器")
    DialogDesc("公益 HTTPS 控制面，不承载媒体与中继。", 10.dp)
    DialogField("账号", m.account, { m.account = it }, "用户名")
    DialogField("密码", m.password, { m.password = it }, "密码", password = true)
    BtnRow {
        DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() }
        DPrimaryButton(if (m.busy) "登录中…" else "登录", Modifier.weight(1f), enabled = !m.busy) {
            val profile = model.snapshot.account.profiles.firstOrNull { it.source == IdentitySource.Official }
            when {
                m.account.isBlank() || m.password.isBlank() -> m.error = "请填写账号和密码"
                profile == null -> m.error = "当前构建未配置官方服务器"
                else -> model.submit(m, UiAction.Login(profile.id, m.account.trim(), m.password)) { model.completeLogin(m) }
            }
        }
    }
    Box(Modifier.fillMaxWidth().padding(top = 14.dp), contentAlignment = Alignment.Center) {
        DTxt("注册账号", color = OreachTheme.colors.primary, size = 14.sp,
            modifier = Modifier.clickable { model.submit(m, UiAction.Unsupported("账号注册")) })
    }
}

@Composable
internal fun OfficialDetailContent(model: DesktopModel, m: OfficialDetailModal) {
    val profile = model.snapshot.account.profiles.firstOrNull { it.source == IdentitySource.Official }
    DialogTitle("官方服务器")
    DialogDesc("公益后端 · 永不收费")
    DialogRow("账号", model.officialAccount)
    DialogRow("地址", profile?.url ?: "未配置")
    DialogRow("线路", model.lines().filter { it.serverId == profile?.id }.joinToString(" / ") { it.name }.ifEmpty { "选择设备后查询" })
    DialogRow("提供", "账号、设备、信令与候选交换")
    profile?.let { ServerStatus(model, it.id) }
    BtnRow {
        DSecondaryButton("退出登录", Modifier.weight(1f), enabled = !m.busy && profile != null) {
            profile?.let { model.submit(m, UiAction.Logout(it.id)) { model.dismiss(m) } }
        }
        DPrimaryButton("关闭", Modifier.weight(1f)) { model.closeModal() }
    }
}

@Composable
internal fun LoginTsContent(model: DesktopModel, m: LoginTsModal) {
    val ts = model.snapshot.tailscale
    val uri = LocalUriHandler.current
    var openedUrl by remember(m) { mutableStateOf<String?>(null) }
    var browserError by remember(m) { mutableStateOf<String?>(null) }
    LaunchedEffect(ts.loggedIn, ts.notice, m.waiting, m.busy, ts.busy, m.error) {
        if (m.waiting && m.visible) {
            if (ts.loggedIn) model.completeLogin(m)
            else if (!m.busy && !ts.busy && (ts.notice != null || m.error != null)) {
                m.error = m.error ?: ts.notice?.message; m.waiting = false
            }
        }
    }
    LaunchedEffect(ts.loginUrl, m.waiting, m.busy, ts.busy) {
        val url = ts.loginUrl
        if (m.visible && m.waiting && !m.busy && !ts.busy && !m.keyMode && url != null && url != openedUrl) {
            if (url.startsWith("https://")) {
                openedUrl = url
                runCatching { uri.openUri(url) }.onSuccess { browserError = null }.onFailure { browserError = "无法打开浏览器，请复制上面的授权地址" }
            } else m.error = "授权地址必须使用 HTTPS"
        }
    }
    fun login(action: UiAction) {
        if (m.busy || ts.busy) return
        m.waiting = true
        model.submit(m, action)
    }
    DialogTitle(if (m.waiting) "等待授权" else "登录 Tailscale")
    DialogDesc(if (m.waiting) "完成授权后会自动更新登录状态" else "不用装 Tailscale 客户端，也不占系统 VPN。")
    if (m.waiting) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            DSpinner(22.dp, OreachTheme.colors.srcTs)
            DTxt(ts.backendState, size = 14.sp)
        }
        ts.loginUrl?.takeIf { !m.keyMode }?.let { CopyValue(model, "授权地址", it) }
        ErrText(browserError)
    } else {
        MethodRow("globe", OreachTheme.colors.srcTs, "浏览器授权登录", "打开 Tailscale 登录页完成授权") {
            m.keyMode = false; login(UiAction.LoginTailscale)
        }
        MethodRow("key", OreachTheme.colors.srcTs, "使用 Auth Key", "粘贴 Tailscale 管理后台生成的密钥") { m.keyMode = true }
    }
    if (m.keyMode && !m.waiting) DialogField("Auth Key", m.key, { m.key = it }, "tskey-auth-…", password = true, mono = true)
    BtnRow {
        DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() }
        if (m.keyMode && !m.waiting) DPrimaryButton("登录", Modifier.weight(1f), enabled = !m.busy && !ts.busy) {
            if (m.key.isBlank()) m.error = "请填写 Auth Key" else login(UiAction.LoginTailscaleKey(m.key.trim()))
        }
        if (m.waiting && m.error != null) DSecondaryButton("重试", Modifier.weight(1f), enabled = !m.busy && !ts.busy) {
            m.waiting = false; openedUrl = null
        }
    }
}

@Composable
internal fun TsDetailContent(model: DesktopModel, m: TsDetailModal) {
    DialogTitle("Tailscale")
    DialogDesc("进程内 Tailnet · 不占系统 VPN")
    DialogRow("账号", model.tsName)
    DialogRow("状态", model.tsTailnet)
    DialogRow("本机名", model.tsMachine)
    CopyValue(model, "本机地址", model.snapshot.tailscale.addresses.joinToString(", "))
    ErrText(model.snapshot.tailscale.notice?.message)
    BtnRow {
        DSecondaryButton("退出登录", Modifier.weight(1f), enabled = !m.busy) {
            model.submit(m, UiAction.LogoutTailscale) { model.dismiss(m) }
        }
        DPrimaryButton("关闭", Modifier.weight(1f)) { model.closeModal() }
    }
}
