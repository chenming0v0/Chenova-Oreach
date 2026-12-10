// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.*

@Composable
internal fun LoginPickModal(state: PhoneUiState) {
    BusinessDialog(onDismiss = state::pop) {
        DialogTitle("登录")
        DialogDesc("三种方式任选，也可以都登录。")
        DialogBody {
            MethodRow(SourceKind.Official, "官方账号", "永不收费，只做打洞", modifier = Modifier.guide(GuideTargetIds.LOGIN_OFFICIAL).prototypeEnter(0, PrototypeEnter.DialogItem), verticalPadding = 12.dp) { state.push(PhoneModal.LoginOfficial()) }
            MethodRow(SourceKind.Server, "自己的服务器", "自建默认带中继", modifier = Modifier.guide(GuideTargetIds.LOGIN_SERVER).prototypeEnter(1, PrototypeEnter.DialogItem), verticalPadding = 12.dp) { state.push(PhoneModal.AddServer()) }
            MethodRow(SourceKind.Tailscale, "Tailscale", "不用装客户端，不占系统 VPN", modifier = Modifier.guide(GuideTargetIds.LOGIN_TS).prototypeEnter(2, PrototypeEnter.DialogItem), verticalPadding = 12.dp) { state.push(PhoneModal.LoginTs()) }
        }
        DialogButtons(top = 6.dp) { PhoneButton("稍后再说", Modifier.weight(1f), primary = false, onClick = state::pop) }
    }
}

@Composable
internal fun LoginOfficialModal(state: PhoneUiState, modal: PhoneModal.LoginOfficial) {
    val profile = state.snapshot.account.profiles.firstOrNull { it.source == IdentitySource.Official }
    DisposableEffect(modal) { onDispose { modal.password = "" } }
    BusinessDialog(onDismiss = state::pop) {
        DialogTitle("登录官方服务器", compact = true)
        DialogDesc("永不收费的公益后端，只做打洞，不提供中转。")
        DialogBody {
            FieldBlock("账号") { PhoneTextField(modal.account, { if (!modal.pending) modal.account = it }, "用户名") }
            FieldBlock("密码") { PhoneTextField(modal.password, { if (!modal.pending) modal.password = it }, "密码", password = true) }
            ModalStatus(state, modal, "正在验证账号…")
            if (profile == null) ErrorText("当前构建未配置官方服务器")
        }
        DialogButtons(top = 12.dp) {
            PhoneButton("取消", Modifier.weight(1f), primary = false, onClick = state::pop)
            PhoneButton("登录", Modifier.weight(1f), enabled = !modal.pending && profile != null) {
                if (modal.account.isBlank() || modal.password.isBlank()) modal.error = "请填写账号和密码"
                else if (profile != null) state.submit(modal, UiAction.Login(profile.id, modal.account.trim(), modal.password)) {
                    if (state.snapshot.orderedIdentities().any { it.id == profile.id }) {
                        state.finishLogin(modal); state.toast("已登录官方服务器")
                    }
                    else modal.error = "账号尚未登录，请检查服务器状态"
                }
            }
        }
        if (profile != null) Box(Modifier.fillMaxWidth().padding(top = 14.dp), contentAlignment = Alignment.Center) {
            DialogLink("注册账号", compact = true) { state.push(PhoneModal.RegisterAccount(profile.id)) }
        }
    }
}

@Composable
internal fun LoginServerModal(state: PhoneUiState, modal: PhoneModal.LoginServer) {
    val profile = state.snapshot.account.profiles.firstOrNull { it.id == modal.profileId }
    DisposableEffect(modal) { onDispose { modal.password = "" } }
    BusinessDialog(onDismiss = state::pop) {
        DialogTitle("登录 ${profile?.name ?: "服务器"}")
        DialogDesc(profile?.url ?: "服务器配置已移除")
        DialogBody {
            FieldBlock("账号") { PhoneTextField(modal.account, { if (!modal.pending) modal.account = it }, "服务器账号") }
            FieldBlock("密码") { PhoneTextField(modal.password, { if (!modal.pending) modal.password = it }, "账号密码", password = true) }
            if (profile != null && state.snapshot.account.needsPinReview(profile, modal.error)) {
                PinReview(state, profile)
            } else ModalStatus(state, modal, "正在验证账号…")
        }
        DialogButtons {
            PhoneButton("取消", Modifier.weight(1f), primary = false, onClick = state::pop)
            PhoneButton("登录", Modifier.weight(1f), enabled = !modal.pending && profile != null) {
                if (modal.account.isBlank() || modal.password.isBlank()) modal.error = "请填写账号和密码"
                else state.submit(modal, UiAction.Login(modal.profileId, modal.account.trim(), modal.password)) {
                    if (state.snapshot.orderedIdentities().any { it.id == modal.profileId }) {
                        state.finishLogin(modal); state.toast("已登录 ${profile?.name ?: "服务器"}")
                    }
                    else modal.error = "账号尚未登录，请检查服务器状态"
                }
            }
        }
        if (profile != null) Box(Modifier.fillMaxWidth().padding(top = 12.dp), contentAlignment = Alignment.Center) {
            DialogLink("注册账号") { state.push(PhoneModal.RegisterAccount(profile.id)) }
        }
    }
}

@Composable
internal fun RegisterAccountModal(state: PhoneUiState, modal: PhoneModal.RegisterAccount) {
    val profile = state.snapshot.account.profiles.firstOrNull { it.id == modal.profileId }
    val mode = state.snapshot.account.registrationModes[modal.profileId]
    LaunchedEffect(modal) {
        if (!modal.modeRequested) {
            modal.modeRequested = true
            state.submit(modal, UiAction.RefreshRegistrationMode(modal.profileId))
        }
    }
    DisposableEffect(modal) { onDispose { modal.draft.clearSecrets() } }
    BusinessDialog(onDismiss = state::pop) {
        DialogTitle("注册账号")
        DialogDesc(profile?.let { "${it.name} · ${it.url}" } ?: "服务器配置已移除")
        DialogBody {
            when (mode) {
                RegistrationMode.Open -> DialogRow("注册方式", "开放注册")
                RegistrationMode.Invite -> DialogRow("注册方式", "需要有效邀请码")
                RegistrationMode.Closed -> ErrorText("此服务器已关闭注册，请联系管理员。")
                RegistrationMode.Unavailable -> ErrorText("此服务器未启用账号服务。")
                null -> if (!modal.pending) DialogDesc("正在读取服务器注册策略。")
            }
            if (mode == RegistrationMode.Open || mode == RegistrationMode.Invite) {
                FieldBlock("用户名") { PhoneTextField(modal.draft.username, { if (!modal.pending) modal.draft.username = it }, "3–32位小写字母、数字或下划线") }
                FieldBlock("密码") { PhoneTextField(modal.draft.password, { if (!modal.pending) modal.draft.password = it }, "10–128位", password = true) }
                DialogDesc(REGISTRATION_PASSWORD_HINT)
                if (mode == RegistrationMode.Invite) FieldBlock("邀请码") {
                    PhoneTextField(modal.draft.inviteCode, { if (!modal.pending) modal.draft.inviteCode = it }, "请输入邀请码", password = true)
                }
            }
            ModalStatus(state, modal, "正在读取注册策略…")
        }
        DialogButtons {
            PhoneButton("取消", Modifier.weight(1f), primary = false, onClick = state::pop)
            if (mode == null && !modal.pending) PhoneButton("重新读取", Modifier.weight(1f), primary = false) {
                state.submit(modal, UiAction.RefreshRegistrationMode(modal.profileId))
            }
            if (mode == RegistrationMode.Open || mode == RegistrationMode.Invite) PhoneButton("创建账号", Modifier.weight(1f),
                enabled = !modal.pending && profile != null) {
                val validationError = modal.draft.validationError()
                when {
                    validationError != null -> modal.error = validationError
                    mode == RegistrationMode.Invite && modal.draft.inviteCode.isBlank() -> modal.error = "请填写邀请码"
                    else -> state.submit(modal, modal.draft.takeAction(modal.profileId)) { state.finishRegistration(modal) }
                }
            }
        }
    }
}

@Composable
internal fun OfficialDetailModal(state: PhoneUiState) {
    val modal = LocalPhoneModal.current.modal
    val profile = state.snapshot.account.profiles.firstOrNull { it.source == IdentitySource.Official }
    val colors = OreachTheme.colors
    BusinessDialog(onDismiss = state::pop) {
        DialogTitle("官方服务器")
        DialogDesc("公益后端 · 永不收费")
        DialogBody {
            DialogRow("账号", state.officialAccount.ifEmpty { "正在验证" })
            state.snapshot.account.officialStatus?.let { DialogRow("状态", it) }
            DialogRow("线路", state.lines().filter { it.src == SourceKind.Official }.joinToString(" / ") { it.name }.ifEmpty { "选择设备后查询" })
            DialogRow("提供", "账号、信令、打洞判定，不提供中继")
            ModalStatus(state, modal)
        }
        DialogButtons {
            PhoneButton("退出登录", Modifier.weight(1f), primary = false, enabled = !modal.pending && profile != null,
                background = colors.poor.copy(alpha = 0.14f), textColor = colors.poor) {
                if (profile != null) state.submit(modal, UiAction.Logout(profile.id)) {
                    if (!state.officialLoggedIn) { state.pop(); state.toast(state.snapshot.account.message ?: "已退出官方服务器") }
                    else modal.error = "登录状态尚未退出"
                }
            }
            PhoneButton("关闭", Modifier.weight(1f), primary = false, onClick = state::pop)
        }
    }
}

@Composable
internal fun LoginTsModal(state: PhoneUiState, modal: PhoneModal.LoginTs) {
    val tunnel = state.snapshot.tailscale
    val uri = LocalUriHandler.current
    val clipboard = LocalClipboardManager.current
    val diagnostics = LocalUiDiagnostics.current
    var openedUrl by remember(modal) { mutableStateOf<String?>(null) }
    var browserError by remember(modal) { mutableStateOf<String?>(null) }
    fun openLogin(url: String) {
        if (!url.startsWith("https://", ignoreCase = true)) { modal.error = "授权地址不是 HTTPS，无法打开"; return }
        diagnostics?.record("tailscale.browser.open.begin")
        runCatching { uri.openUri(url) }
            .onSuccess { browserError = null; diagnostics?.record("tailscale.browser.open.accepted") }
            .onFailure {
                browserError = "无法打开浏览器，请复制授权链接到浏览器登录"
                diagnostics?.record("tailscale.browser.open.failed\n${it.stackTraceToString()}")
            }
    }
    LaunchedEffect(modal.waiting, tunnel.loginUrl, tunnel.ready, modal.pending) {
        if (modal.waiting && !modal.closing) {
            if (tunnel.ready && !modal.pending) {
                state.finishLogin(modal)
                state.toast(if (tunnel.appTagAssigned) "已接入 Tailnet" else "已登录 Tailscale；设备标签需由管理员批准后才能互相发现")
            }
            else tunnel.loginUrl?.let { url -> if (openedUrl != url) { openedUrl = url; openLogin(url) } }
        }
    }
    DisposableEffect(modal) { onDispose { modal.key = "" } }
    BusinessDialog(onDismiss = state::pop) {
        DialogTitle(if (modal.waiting) "等待授权" else "登录 Tailscale")
        DialogDesc(if (modal.waiting) "请在浏览器完成授权，授权结果会自动更新。" else "只需登录 Tailscale；设备互相发现需要管理员批准 Oreach 专用标签。")
        DialogBody {
            if (modal.waiting) {
                SelectionContainer {
                    WaitingBox(tunnel.loginUrl ?: "正在获取授权地址…", OreachTheme.colors.srcTs,
                        "在浏览器登录后返回，授权结果会自动更新", refreshMark = true)
                }
                tunnel.loginUrl?.let { url ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                        DialogLink("复制授权链接") {
                            runCatching { clipboard.setText(AnnotatedString(url)) }
                                .onSuccess { state.toast("已复制授权链接"); diagnostics?.record("tailscale.browser.link_copied") }
                                .onFailure { state.toast("剪贴板写入失败，请长按链接复制") }
                        }
                        DialogLink("重新打开授权页") { openLogin(url) }
                    }
                }
                ErrorText(browserError)
            } else {
                MethodRow(SourceKind.Tailscale, "浏览器授权登录", "打开 Tailscale 登录页完成授权", icon = "globe", modifier = Modifier.prototypeEnter(0, PrototypeEnter.DialogItem)) {
                    if (!modal.pending) {
                        diagnostics?.record("tailscale.browser.login_clicked")
                        state.startTailscaleWait(modal)
                    }
                }
                MethodRow(SourceKind.Tailscale, "使用 Auth Key", "粘贴 Tailscale 管理后台生成的密钥", icon = "key", modifier = Modifier.prototypeEnter(1, PrototypeEnter.DialogItem)) { modal.keyMode = true }
                if (modal.keyMode) {
                    FieldBlock("Auth Key") { PhoneTextField(modal.key, { if (!modal.pending) modal.key = it }, "tskey-auth-…", password = true, mono = true) }
                    if (modal.key.isNotBlank() && !modal.key.trim().startsWith("tskey-")) Footnote("Tailscale Auth Key 通常以 tskey- 开头")
                }
            }
            if (!modal.waiting) ModalStatus(state, modal, "正在接入 Tailnet…")
            else ErrorText(modal.error ?: tunnel.notice?.message)
            if (modal.waiting && !modal.pending && (modal.error != null || tunnel.notice != null)) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    DialogLink("重新请求授权") { openedUrl = null; state.startTailscaleWait(modal) }
                }
            }
        }
        DialogButtons {
            PhoneButton(if (modal.waiting) "关闭" else "取消", Modifier.weight(1f), primary = false, onClick = state::pop)
            if (!modal.waiting && modal.keyMode) PhoneButton("登录", Modifier.weight(1f), enabled = !modal.pending) {
                if (modal.key.isBlank()) modal.error = "请填写 Auth Key"
                else state.submit(modal, UiAction.LoginTailscaleKey(modal.key.trim())) {
                    modal.key = ""
                    if (state.tsLoggedIn) {
                        state.finishLogin(modal)
                        state.toast(if (state.snapshot.tailscale.appTagAssigned) "已接入 Tailnet" else "已登录 Tailscale；设备标签需由管理员批准后才能互相发现")
                    } else modal.error = "Tailnet 尚未完成登录"
                }
            }
        }
    }
}

@Composable
internal fun TsDetailModal(state: PhoneUiState) {
    val modal = LocalPhoneModal.current.modal
    val colors = OreachTheme.colors
    var hostname by remember(modal) { mutableStateOf(state.tsMachine) }
    BusinessDialog(onDismiss = state::pop) {
        DialogTitle("Tailscale")
        DialogDesc("进程内 Tailnet · 不占系统 VPN")
        DialogBody {
            DialogRow("账号", state.tsName)
            DialogRow("状态", state.tsTailnet)
            DialogRow("设备标签", if (state.snapshot.tailscale.appTagAssigned) "已获管理员批准" else "尚未获管理员批准")
            if (!state.snapshot.tailscale.appTagAssigned) Footnote("请管理员在 Tailscale 策略中授权当前账号申请 tag:mofo-remote，并允许带此标签的设备互访。")
            if (state.tsMachine.isNotBlank()) DialogRow("本机名", state.tsMachine)
            FieldBlock("修改本机名") { PhoneTextField(hostname, { if (!modal.pending) hostname = it }, "Tailscale 设备名") }
            Footnote("名称会同步到 Tailnet，并在应用重启后保留；最多 63 字节，不能含空格、斜杠或反斜杠。设备识别使用专用标签。")
            DialogRow("线路", "优先点对点直连，打不通时走 DERP 中转")
            ModalStatus(state, modal)
        }
        DialogButtons {
            PhoneButton("保存", Modifier.weight(1f), enabled = !modal.pending && hostname.isNotBlank() &&
                hostname.trim().encodeToByteArray().size <= 63 && hostname.trim() != state.tsMachine) {
                state.submit(modal, UiAction.RenameTailscale(hostname.trim())) {
                    hostname = state.tsMachine
                    state.toast("Tailscale 本机名已更新")
                }
            }
            PhoneButton("退出登录", Modifier.weight(1f), primary = false, enabled = !modal.pending,
                background = colors.poor.copy(alpha = 0.14f), textColor = colors.poor) {
                state.submit(modal, UiAction.LogoutTailscale) {
                    if (!state.tsLoggedIn) { state.pop(); state.toast("已退出 Tailscale") } else modal.error = "Tailnet 尚未退出"
                }
            }
            PhoneButton("关闭", Modifier.weight(1f), primary = false, onClick = state::pop)
        }
    }
}
