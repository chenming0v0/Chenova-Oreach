// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.*

@Composable
internal fun ColumnScope.LoginPickContent(model: DesktopModel) {
    val c = OreachTheme.colors
    DialogTitle("登录")
    DialogDesc("三种方式任选，也可以都登录。", 10.dp)
    DDialogBody {
        Column(Modifier.prototypeEnter(0, PrototypeEnter.DialogItem)) { MethodRow("srv", c.srcOfficial, "官方账号", "永不收费，只做打洞", GuideTargetIds.LOGIN_OFFICIAL) { model.openModal(LoginOfficialModal()) } }
        Column(Modifier.prototypeEnter(1, PrototypeEnter.DialogItem)) { MethodRow("srv", c.srcServer, "自己的服务器", "自建默认带中继", GuideTargetIds.LOGIN_SERVER) { model.openModal(AddServerModal()) } }
        Column(Modifier.prototypeEnter(2, PrototypeEnter.DialogItem)) { MethodRow("srv", c.srcTs, "Tailscale", "不用装客户端，不占系统 VPN", GuideTargetIds.LOGIN_TS) { model.openModal(LoginTsModal()) } }
    }
    BtnRow { DSecondaryButton("稍后再说", Modifier.weight(1f)) { model.closeModal() } }
}

@Composable
internal fun ColumnScope.LoginOfficialContent(model: DesktopModel, m: LoginOfficialModal) {
    val profile = model.snapshot.account.profiles.firstOrNull { it.source == IdentitySource.Official }
    val qrLogin = LocalOfficialQrLogin.current
    val encoder = LocalDesktopQrEncoder.current
    var showQr by remember(m) { mutableStateOf(false) }
    if (showQr && qrLogin != null && encoder != null) {
        DesktopQrLoginContent(qrLogin, encoder, onBack = { showQr = false }) {
            if (m.visible) { model.completeLogin(m); model.showToast("已扫码登录官方服务器") }
        }
        return
    }
    DialogTitle("登录官方服务器")
    DialogDesc("永不收费的公益后端，只做打洞，不提供中转。", 10.dp)
    DDialogBody {
        DialogField("账号", m.account, { if (!m.busy) m.account = it }, "用户名")
        DialogField("密码", m.password, { if (!m.busy) m.password = it }, "密码", password = true)
        ErrText(m.error ?: if (profile == null) "当前构建未配置官方服务器" else null)
        if (profile != null && qrLogin != null && encoder != null) DDialogLink("手机扫码登录") {
            if (!m.busy) { m.password = ""; showQr = true }
        }
    }
    BtnRow {
        DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() }
        DPrimaryButton(if (m.busy) "登录中…" else "登录", Modifier.weight(1f), enabled = !m.busy && profile != null) {
            when {
                m.account.isBlank() || m.password.isBlank() -> m.error = "请填写账号和密码"
                profile == null -> m.error = "当前构建未配置官方服务器"
                else -> model.submit(m, UiAction.Login(profile.id, m.account.trim(), m.password)) {
                    if (model.snapshot.orderedIdentities().any { it.id == profile.id }) {
                        model.completeLogin(m); model.showToast("已登录官方服务器")
                    } else m.error = "账号尚未登录，请检查服务器状态"
                }
            }
        }
    }
    if (profile != null) Box(Modifier.fillMaxWidth().padding(top = 14.dp), contentAlignment = Alignment.Center) {
        DTxt("注册账号", color = OreachTheme.colors.primary, size = 14.sp,
            modifier = Modifier.clickable { model.openModal(RegistrationAccountModal(profile.id)) })
    }
}

@Composable
internal fun RegistrationAccountContent(model: DesktopModel, m: RegistrationAccountModal) {
    val profile = model.snapshot.account.profiles.firstOrNull { it.id == m.profileId }
    val mode = model.snapshot.account.registrationModes[m.profileId]
    LaunchedEffect(m) {
        if (!m.modeRequested) {
            m.modeRequested = true
            model.submit(m, UiAction.RefreshRegistrationMode(m.profileId))
        }
    }
    DialogTitle("注册账号")
    DialogDesc(profile?.let { "${it.name} · ${it.url}" } ?: "服务器配置已移除")
    when (mode) {
        RegistrationMode.Open -> DialogDesc("开放注册", 4.dp)
        RegistrationMode.Invite -> DialogDesc("需要有效邀请码", 4.dp)
        RegistrationMode.Closed -> DialogDesc("此服务器已关闭注册，请联系管理员。", 4.dp)
        RegistrationMode.Unavailable -> DialogDesc("此服务器未启用账号服务。", 4.dp)
        null -> if (!m.busy) DialogDesc("正在读取服务器注册策略。", 4.dp)
    }
    if (mode == RegistrationMode.Open || mode == RegistrationMode.Invite) {
        DialogField("用户名", m.draft.username, { if (!m.busy) m.draft.username = it }, "3–32位小写字母、数字或下划线")
        DialogField("密码", m.draft.password, { if (!m.busy) m.draft.password = it }, "10–128位", password = true)
        DialogDesc(REGISTRATION_PASSWORD_HINT, 4.dp)
        if (mode == RegistrationMode.Invite) DialogField("邀请码", m.draft.inviteCode,
            { if (!m.busy) m.draft.inviteCode = it }, "请输入邀请码", password = true)
    }
    BtnRow {
        DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() }
        if (mode == null && !m.busy) DSecondaryButton("重新读取", Modifier.weight(1f)) {
            model.submit(m, UiAction.RefreshRegistrationMode(m.profileId))
        }
        if (mode == RegistrationMode.Open || mode == RegistrationMode.Invite) DPrimaryButton("创建账号", Modifier.weight(1f),
            enabled = !m.busy && profile != null) {
            val validationError = m.draft.validationError()
            when {
                validationError != null -> m.error = validationError
                mode == RegistrationMode.Invite && m.draft.inviteCode.isBlank() -> m.error = "请填写邀请码"
                else -> model.submit(m, m.draft.takeAction(m.profileId)) { model.completeRegistration(m) }
            }
        }
    }
}

@Composable
internal fun ColumnScope.OfficialDetailContent(model: DesktopModel, m: OfficialDetailModal) {
    val profile = model.snapshot.account.profiles.firstOrNull { it.source == IdentitySource.Official }
    DialogTitle("官方服务器")
    DialogDesc("公益后端 · 永不收费")
    DDialogBody {
        DialogRow("账号", model.officialAccount)
        model.snapshot.account.officialStatus?.let { DialogRow("状态", it) }
        DialogRow("线路", model.lines().filter { it.src == "official" }.joinToString(" / ") { it.name }.ifEmpty { "选择设备后查询" })
        DialogRow("提供", "账号、信令、打洞判定，不提供中继")
        ErrText(m.error)
    }
    BtnRow {
        DSecondaryButton("退出登录", Modifier.weight(1f), enabled = !m.busy && profile != null, danger = true) {
            profile?.let { model.submit(m, UiAction.Logout(it.id)) {
                if (!model.officialLoggedIn) { model.dismiss(m); model.showToast(model.snapshot.account.message ?: "已退出官方服务器") }
                else m.error = "登录状态尚未退出"
            } }
        }
        DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() }
    }
}

@Composable
internal fun ColumnScope.LoginTsContent(model: DesktopModel, m: LoginTsModal) {
    val ts = model.snapshot.tailscale
    val uri = LocalUriHandler.current
    var openedUrl by remember(m) { mutableStateOf<String?>(null) }
    var browserError by remember(m) { mutableStateOf<String?>(null) }
    LaunchedEffect(ts.ready, ts.notice, m.waiting, m.busy, ts.busy, m.error) {
        if (m.waiting && m.visible) {
            if (ts.ready && !m.busy) {
                model.completeLogin(m)
                model.showToast(if (ts.appTagAssigned) "已接入 Tailnet" else "已登录 Tailscale；设备标签需由管理员批准后才能互相发现")
            }
            else if (!m.busy && !ts.busy && ((ts.notice != null && !ts.reconnecting) || m.error != null)) {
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
    val waitingForBrowser = m.waiting && !m.keyMode
    val colors = OreachTheme.colors
    DialogTitle(if (waitingForBrowser) "等待授权" else "登录 Tailscale")
    DialogDesc(if (waitingForBrowser) "请在浏览器完成授权，授权结果会自动更新。" else "只需登录 Tailscale；设备互相发现需要管理员批准 Oreach 专用标签。")
    DDialogBody {
        if (waitingForBrowser) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 6.dp).clip(RoundedCornerShape(18.dp))
                .background(if (colors.isDark) colors.surface3 else colors.surface2).heightIn(min = 80.dp)
                .padding(horizontal = 16.dp, vertical = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                PrototypeRefreshMark(colors.srcTs)
                Column(Modifier.weight(1f)) {
                    DTxt(ts.loginUrl ?: "正在获取授权地址…", size = 13.5.sp, maxLines = 3)
                    DTxt("正在接入 Tailnet…", size = 12.sp, color = colors.onSurface2)
                }
            }
            ts.loginUrl?.let { url ->
                CopyValue(model, "授权地址", url)
                DDialogLink("重新打开授权页") {
                    if (url.startsWith("https://", ignoreCase = true)) {
                        runCatching { uri.openUri(url) }.onSuccess { browserError = null }
                            .onFailure { browserError = "无法打开浏览器，请复制上面的授权地址" }
                    }
                }
            }
            ErrText(browserError)
        } else {
            Column(Modifier.prototypeEnter(0, PrototypeEnter.DialogItem)) {
                MethodRow("globe", colors.srcTs, "浏览器授权登录", "打开 Tailscale 登录页完成授权") {
                    if (!m.busy && !ts.busy) { m.keyMode = false; login(UiAction.LoginTailscale) }
                }
            }
            Column(Modifier.prototypeEnter(1, PrototypeEnter.DialogItem)) {
                MethodRow("key", colors.srcTs, "使用 Auth Key", "粘贴 Tailscale 管理后台生成的密钥") { if (!m.busy) m.keyMode = true }
            }
        }
        if (m.keyMode && !waitingForBrowser) {
            DialogField("Auth Key", m.key, { if (!m.busy) m.key = it }, "tskey-auth-…", password = true, mono = true)
            if (m.key.isNotBlank() && !m.key.trim().startsWith("tskey-")) DialogDesc("Tailscale Auth Key 通常以 tskey- 开头", 0.dp)
        }
        ErrText(m.error)
    }
    BtnRow {
        DSecondaryButton(if (waitingForBrowser) "关闭" else "取消", Modifier.weight(1f)) { model.closeModal() }
        if (m.keyMode && !waitingForBrowser) DPrimaryButton(if (m.busy) "登录中…" else "登录", Modifier.weight(1f), enabled = !m.busy && !ts.busy && !m.waiting) {
            if (m.key.isBlank()) m.error = "请填写 Auth Key" else login(UiAction.LoginTailscaleKey(m.key.trim()))
        }
        if (m.waiting && m.error != null) DSecondaryButton("重试", Modifier.weight(1f), enabled = !m.busy && !ts.busy) {
            m.waiting = false; openedUrl = null
        }
    }
}

@Composable
internal fun ColumnScope.TsDetailContent(model: DesktopModel, m: TsDetailModal) {
    var hostname by remember(m) { mutableStateOf(model.tsMachine) }
    DialogTitle("Tailscale")
    DialogDesc("进程内 Tailnet · 不占系统 VPN")
    DDialogBody {
        DialogRow("账号", model.tsName)
        DialogRow("状态", model.tsTailnet)
        DialogRow("设备标签", if (model.snapshot.tailscale.appTagAssigned) "已获管理员批准" else "尚未获管理员批准")
        if (!model.snapshot.tailscale.appTagAssigned) DialogDesc("请管理员在 Tailscale 策略中授权当前账号申请 tag:mofo-remote，并允许带此标签的设备互访。", 2.dp)
        if (model.tsMachine.isNotBlank()) DialogRow("本机名", model.tsMachine)
        DialogField("修改本机名", hostname, { if (!m.busy) hostname = it }, "Tailscale 设备名")
        DialogDesc("名称会同步到 Tailnet，并在应用重启后保留；最多 63 字节，不能含空格、斜杠或反斜杠。设备识别使用专用标签。", 2.dp)
        DialogRow("线路", "优先点对点直连，打不通时走 DERP 中转")
        ErrText(m.error ?: model.snapshot.tailscale.notice?.message)
    }
    BtnRow {
        DPrimaryButton("保存名称", Modifier.weight(1f), enabled = !m.busy && hostname.isNotBlank() &&
            hostname.trim().encodeToByteArray().size <= 63 && hostname.trim() != model.tsMachine) {
            model.submit(m, UiAction.RenameTailscale(hostname.trim())) {
                hostname = model.tsMachine
                model.showToast("Tailscale 本机名已更新")
            }
        }
        DSecondaryButton("退出登录", Modifier.weight(1f), enabled = !m.busy, danger = true) {
            model.submit(m, UiAction.LogoutTailscale) {
                if (!model.tsLoggedIn) { model.dismiss(m); model.showToast("已退出 Tailscale") }
                else m.error = "Tailnet 尚未退出"
            }
        }
        DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() }
    }
}
