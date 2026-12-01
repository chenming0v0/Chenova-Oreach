// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

@Composable
fun PhoneModalHost(state: PhoneUiState) {
    val modal = state.top() ?: return
    if (modal is PhoneModal.Scan) {
        PhoneScanPage(state, modal)
        return
    }
    when (modal) {
        is PhoneModal.LoginPick -> LoginPickModal(state)
        is PhoneModal.LoginOfficial -> LoginOfficialModal(state, modal)
        is PhoneModal.OfficialDetail -> OfficialDetailModal(state)
        is PhoneModal.LoginTs -> LoginTsModal(state, modal)
        is PhoneModal.TsDetail -> TsDetailModal(state)
        is PhoneModal.AddServer -> AddServerModal(state, modal)
        is PhoneModal.ServerDetail -> ServerDetailModal(state, modal)
        is PhoneModal.Account -> AccountModal(state)
        is PhoneModal.DisplayPick -> DisplayPickModal(state)
        is PhoneModal.FilterPick -> FilterPickModal(state)
        is PhoneModal.RoutePick -> RoutePickModal(state)
        is PhoneModal.ConnectRoute -> ConnectRouteModal(state, modal)
        is PhoneModal.DeviceInfo -> DeviceInfoModal(state, modal)
        is PhoneModal.Connect -> ConnectModal(state, modal)
        is PhoneModal.Assist -> AssistModal(state, modal)
        is PhoneModal.Recent -> RecentModal(state)
        is PhoneModal.Favorites -> FavoritesModal(state)
        is PhoneModal.Settings -> SettingsModal(state)
        is PhoneModal.Licenses -> LicensesModal(state)
        is PhoneModal.HowAdd -> HowAddModal(state)
        is PhoneModal.Scan -> Unit
    }
}

@Composable
private fun MethodRow(kind: SourceKind, title: String, sub: String, icon: String = kind.icon, onClick: () -> Unit) {
    val c = OreachTheme.colors
    Pressable(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 10.dp)
            .clip(RoundedCornerShape(18.dp)).background(c.surface3),
        scale = 0.93f,
        onClick = onClick,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SourceSquare(kind, 30.dp, icon = icon)
            Column(Modifier.weight(1f)) {
                PText(title, PhoneType.rowTitle, maxLines = 1)
                Spacer(Modifier.height(3.dp))
                PText(sub, PhoneType.small, c.onSurface2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            ChevronRight()
        }
    }
}

@Composable
private fun ErrorText(text: String?, modifier: Modifier = Modifier) {
    if (text != null) {
        PText(text, PhoneType.caption, OreachTheme.colors.poor, modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp))
    }
}

@Composable
private fun LoginPickModal(state: PhoneUiState) {
    PhoneDialog(onDismiss = { state.pop() }) {
        DialogTitle("登录")
        DialogDesc("三种方式任选，也可以都登录。")
        MethodRow(SourceKind.Official, "官方账号", "永不收费，只做打洞") { state.push(PhoneModal.LoginOfficial()) }
        MethodRow(SourceKind.Server, "自己的服务器", "自建默认带中继") { state.push(PhoneModal.AddServer()) }
        MethodRow(SourceKind.Tailscale, "Tailscale", "不用装客户端，不占系统 VPN") { state.push(PhoneModal.LoginTs()) }
        DialogButtons {
            PhoneButton("稍后再说", Modifier.weight(1f), primary = false) { state.pop() }
        }
    }
}

@Composable
private fun LoginOfficialModal(state: PhoneUiState, modal: PhoneModal.LoginOfficial) {
    PhoneDialog(onDismiss = { state.pop() }) {
        DialogTitle("登录官方服务器")
        DialogDesc("永不收费的公益后端，只做打洞，不提供中转。")
        FieldBlock("账号") {
            PhoneTextField(modal.account, { modal.account = it }, "用户名或邮箱")
        }
        FieldBlock("密码") {
            PhoneTextField(modal.password, { modal.password = it }, "密码", password = true)
        }
        ErrorText(modal.error)
        DialogButtons {
            PhoneButton("取消", Modifier.weight(1f), primary = false) { state.pop() }
            PhoneButton("登录", Modifier.weight(1f)) {
                if (modal.account.isBlank() || modal.password.isBlank()) {
                    modal.error = "请填写账号和密码"
                } else {
                    state.officialLoggedIn = true
                    state.officialAccount = modal.account.trim()
                    state.pop()
                    if (state.top() is PhoneModal.LoginPick) state.pop()
                    state.toast("已登录官方服务器")
                }
            }
        }
        Box(Modifier.fillMaxWidth().padding(top = 14.dp), contentAlignment = Alignment.Center) {
            DialogLink("注册账号") { state.toast("「注册账号」在原型里没有展开") }
        }
    }
}

@Composable
private fun OfficialDetailModal(state: PhoneUiState) {
    val c = OreachTheme.colors
    PhoneDialog(onDismiss = { state.pop() }) {
        DialogTitle("官方服务器")
        DialogDesc("公益后端 · 日本 · 永不收费")
        DialogBody {
            DialogRow("账号", state.officialAccount)
            DialogRow("线路", state.officialLines.joinToString(" / ") { it.name })
            DialogRow("提供", "账号、信令、打洞判定（不提供中继）")
        }
        DialogButtons {
            PhoneButton("退出登录", Modifier.weight(1f), primary = false, background = c.poor.copy(alpha = 0.14f), textColor = c.poor) {
                state.logoutOfficial()
                state.pop()
                state.toast("已退出官方服务器")
            }
            PhoneButton("关闭", Modifier.weight(1f), primary = false) { state.pop() }
        }
    }
}

@Composable
private fun LoginTsModal(state: PhoneUiState, modal: PhoneModal.LoginTs) {
    val c = OreachTheme.colors
    if (modal.waiting) {
        PhoneDialog(onDismiss = { state.pop() }) {
            DialogTitle("等待授权")
            DialogDesc("已在浏览器打开 Tailscale 登录页，完成授权后会自动回到这里")
            WaitingBox("login.tailscale.com/a/7f3k2q9d", c.srcTs, "正在接入 Tailnet…")
            DialogButtons {
                PhoneButton("取消", Modifier.weight(1f), primary = false) { state.pop() }
            }
        }
        return
    }
    PhoneDialog(onDismiss = { state.pop() }) {
        DialogTitle("登录 Tailscale")
        DialogDesc("不用装 Tailscale 客户端，也不占系统 VPN。")
        MethodRow(SourceKind.Tailscale, "浏览器授权登录", "打开 Tailscale 登录页完成授权", icon = "globe") {
            state.startTailscaleWait(modal)
        }
        MethodRow(SourceKind.Tailscale, "使用 Auth Key", "粘贴 Tailscale 管理后台生成的密钥", icon = "key") {
            modal.keyMode = true
            if (modal.key.isBlank()) modal.key = "tskey-auth-kQ7xN2CNTRL-9fG3hV6pLwR8mZt"
        }
        if (modal.keyMode) {
            FieldBlock("Auth Key") {
                PhoneTextField(modal.key, { modal.key = it }, "tskey-auth-…", mono = true)
            }
            ErrorText(modal.error)
        }
        DialogButtons {
            PhoneButton("取消", Modifier.weight(1f), primary = false) { state.pop() }
            if (modal.keyMode) {
                PhoneButton("登录", Modifier.weight(1f)) {
                    if (!modal.key.startsWith("tskey-")) {
                        modal.error = "Auth Key 应以 tskey- 开头"
                    } else {
                        state.tsLoggedIn = true
                        state.pop()
                        if (state.top() is PhoneModal.LoginPick) state.pop()
                        state.toast("已接入 Tailnet · ${state.tsTailnet}")
                    }
                }
            }
        }
    }
}

@Composable
private fun TsDetailModal(state: PhoneUiState) {
    val c = OreachTheme.colors
    PhoneDialog(onDismiss = { state.pop() }) {
        DialogTitle("Tailscale")
        DialogDesc("进程内 Tailnet · 不占系统 VPN")
        DialogBody {
            DialogRow("账号", state.tsName)
            DialogRow("Tailnet", state.tsTailnet)
            DialogRow("本机名", state.tsMachine)
            DialogRow("线路", "直连优先，打不通时走 DERP 中转")
        }
        DialogButtons {
            PhoneButton("退出登录", Modifier.weight(1f), primary = false, background = c.poor.copy(alpha = 0.14f), textColor = c.poor) {
                state.logoutTailscale()
                state.pop()
                state.toast("已退出 Tailscale")
            }
            PhoneButton("关闭", Modifier.weight(1f), primary = false) { state.pop() }
        }
    }
}

@Composable
private fun AddServerModal(state: PhoneUiState, modal: PhoneModal.AddServer) {
    val c = OreachTheme.colors
    PhoneDialog(onDismiss = { state.pop() }) {
        DialogSteps(modal.step)
        when (modal.step) {
            1 -> {
                DialogTitle("添加服务器")
                DialogDesc("在服务器上运行部署 TUI，把它输出的两项凭证（地址和证书指纹）粘贴到这里")
                FieldBlock("服务器地址") {
                    PhoneTextField(modal.url, { modal.url = it }, "https://")
                }
                FieldBlock("证书指纹（SHA-256）") {
                    PhoneTextField(modal.fp, { modal.fp = it }, "64 位十六进制", mono = true)
                }
                ErrorText(modal.error)
                DialogButtons {
                    PhoneButton("粘贴凭证", Modifier.weight(1f), primary = false, leadingIcon = "paste") {
                        modal.url = state.sampleCred.first
                        modal.fp = state.sampleCred.second
                        modal.error = null
                    }
                    PhoneButton("下一步", Modifier.weight(1f)) {
                        val url = modal.url.trim()
                        when {
                            url.isEmpty() -> modal.error = "请填写服务器地址"
                            !url.startsWith("https://", ignoreCase = true) ->
                                modal.error = "只支持 https:// 地址，明文 http 连接会被拒绝"
                            state.fpGroups(modal.fp).joinToString("").length != 64 ->
                                modal.error = "指纹应为 64 位十六进制（SHA-256）"
                            else -> {
                                modal.url = url
                                if (modal.name.isBlank()) {
                                    modal.name = if (url == state.sampleCred.first) {
                                        state.sampleCred.third
                                    } else {
                                        state.hostOf(url).split(Regex("[.:]")).firstOrNull().orEmpty()
                                    }
                                }
                                modal.step = 2
                                modal.error = null
                            }
                        }
                    }
                }
            }
            2 -> {
                DialogTitle("核对证书指纹")
                DialogDesc("请与 TUI 输出逐段核对，一致才信任。")
                FingerprintBox(state.fpGroups(modal.fp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    PhoneIcon("shield", 18.dp, c.onSurface2, 1.8f)
                    Spacer(Modifier.width(8.dp))
                    PText(state.hostOf(modal.url), PhoneType.label, c.onSurface2)
                }
                DialogButtons {
                    PhoneButton("返回", Modifier.weight(1f), primary = false) {
                        modal.step = 1
                        modal.error = null
                    }
                    PhoneButton("信任并继续", Modifier.weight(1f)) {
                        modal.step = 3
                        if (modal.pwd.isBlank()) modal.pwd = "home-relay-2026"
                        modal.error = null
                    }
                }
            }
            else -> {
                DialogTitle("登录 ${state.hostOf(modal.url)}")
                DialogDesc("账号只存在你自己的服务器上，数据不经过官方后端")
                FieldBlock("名称") {
                    PhoneTextField(modal.name, { modal.name = it }, "部署时在 TUI 里填的名字")
                }
                FieldBlock("密码") {
                    PhoneTextField(modal.pwd, { modal.pwd = it }, "TUI 部署时设置的密码", password = true)
                }
                ErrorText(modal.error)
                DialogButtons {
                    PhoneButton("返回", Modifier.weight(1f), primary = false) {
                        modal.step = 2
                        modal.error = null
                    }
                    PhoneButton("登录", Modifier.weight(1f)) {
                        if (modal.name.isBlank() || modal.pwd.isBlank()) {
                            modal.error = "请填写名称和密码"
                        } else {
                            val server = state.addServer(modal.name.trim(), modal.url, modal.fp, true)
                            state.pop()
                            if (state.top() is PhoneModal.LoginPick) state.pop()
                            state.toast("已添加 ${server.name}")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ServerDetailModal(state: PhoneUiState, modal: PhoneModal.ServerDetail) {
    val c = OreachTheme.colors
    val server = state.servers.firstOrNull { it.id == modal.id } ?: run {
        state.pop()
        return
    }
    val line = state.line("srv-${server.id}")
    PhoneDialog(onDismiss = { state.pop() }) {
        DialogTitle(server.name)
        DialogDesc("自有服务器 · ${if (server.relay) "打洞 + 中继" else "仅打洞"}${if (server.loggedIn) "" else " · 未登录"}")
        DialogBody {
            DialogRow("地址", server.url)
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                PText("延迟", PhoneType.label, c.onSurface2, Modifier.width(72.dp))
                if (server.loggedIn && line != null) {
                    PhoneLatency(state.latOf(line), if (line.offline) "off" else state.level(state.latOf(line)), line.offline, state.measuring)
                } else {
                    PText("未登录", PhoneType.body)
                }
            }
            DialogRow("证书指纹", state.fpGroups(server.fp).joinToString(" "), mono = true)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 24.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PText("官方转交", PhoneType.label, c.onSurface2, Modifier.width(72.dp))
                Column(Modifier.weight(1f)) {
                    PText("接受官方转交的穿透申请", PhoneType.body)
                    Spacer(Modifier.height(3.dp))
                    PText("开启后，只登录官方账号的伙伴也能连过来。", PhoneType.caption, c.onSurface2)
                }
                PhoneSwitch(server.fed, onToggle = {
                    state.updateServer(server.id) { it.copy(fed = !it.fed) }
                    state.toast(if (server.fed) "${server.name} 不再接受官方转交" else "${server.name} 已接受官方转交")
                })
            }
        }
        if (!server.loggedIn) {
            DialogButtons {
                PhoneButton("登录这台服务器", Modifier.weight(1f)) {
                    state.updateServer(server.id) { it.copy(loggedIn = true) }
                    state.pop()
                    state.toast("已登录")
                }
            }
        } else if (server.online) {
            DialogButtons {
                PhoneButton("设为默认线路", Modifier.weight(1f)) {
                    state.routeMode = "manual"
                    state.routeId = "srv-${server.id}"
                    state.toast("已切换到 ${server.name}")
                }
            }
        }
        DialogButtons {
            PhoneButton("删除服务器", Modifier.weight(1f), primary = false, background = c.poor.copy(alpha = 0.14f), textColor = c.poor) {
                state.removeServer(server.id)
                state.pop()
                state.toast("已删除服务器")
            }
            PhoneButton("关闭", Modifier.weight(1f), primary = false) { state.pop() }
        }
    }
}

@Composable
private fun AccountModal(state: PhoneUiState) {
    val c = OreachTheme.colors
    val ids = state.identities()
    val shown = state.shownIdentity()
    PhoneDialog(onDismiss = { state.pop() }) {
        DialogTitle("我的账号")
        DialogDesc("「我的」页默认按 官方服务器 > 自有服务器 > Tailscale 显示")
        DialogBody {
            DialogSection("已登录 ${ids.size}")
            ids.forEach { identity ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SourceSquare(identity.kind, 22.dp)
                    Column(Modifier.weight(1f)) {
                        PText(identity.name, PhoneType.body.copy(fontWeight = FontWeight.Medium))
                        PText(
                            identity.label + (identity.extra?.let { " · $it" } ?: ""),
                            PhoneType.caption, c.onSurface2,
                        )
                    }
                    if (shown?.key == identity.key) PhoneTag("显示中", c.primary)
                }
            }
            PhoneRow(
                title = "在「我的」页显示",
                onClick = { state.push(PhoneModal.DisplayPick()) },
                modifier = Modifier.padding(top = 4.dp),
            ) {
                PText(
                    if (state.display == "auto" || ids.none { it.key == state.display }) "自动" else shown?.name.orEmpty(),
                    PhoneType.label, c.onSurface2,
                )
                ChevronRight()
            }
        }
        DialogButtons {
            PhoneButton("管理登录", Modifier.weight(1f), primary = false) {
                state.closeAll()
                state.selectTab(PhoneTab.Servers)
            }
            PhoneButton("完成", Modifier.weight(1f)) { state.pop() }
        }
        Box(Modifier.fillMaxWidth().padding(top = 14.dp), contentAlignment = Alignment.Center) {
            DialogLink("退出全部登录", c.poor) {
                state.logoutAll()
                state.closeAll()
                state.toast("已退出全部登录")
            }
        }
    }
}

@Composable
private fun DisplayPickModal(state: PhoneUiState) {
    val c = OreachTheme.colors
    val ids = state.identities()
    val auto = ids.firstOrNull()
    PhoneDialog(onDismiss = { state.pop() }) {
        DialogTitle("「我的」页显示")
        DialogDesc("登录多个身份时，选择头部显示哪一个")
        DialogBody {
            SpinnerOption(
                selected = state.display == "auto" || ids.none { it.key == state.display },
                squareColor = c.primary,
                icon = "bolt",
                title = "自动",
                sub = "官方服务器 > 自有服务器 > Tailscale" + (auto?.let { "（现在是 ${it.name}）" } ?: ""),
            ) { state.display = "auto" }
            ids.forEach { identity ->
                SpinnerOption(
                    selected = state.display == identity.key,
                    squareColor = sourceColor(identity.kind, c),
                    icon = identity.kind.icon,
                    title = "${identity.label} · ${identity.name}",
                ) { state.display = identity.key }
            }
        }
        DialogButtons {
            PhoneButton("确定", Modifier.weight(1f), primary = false) { state.pop() }
        }
    }
}

@Composable
private fun SpinnerOption(
    selected: Boolean,
    squareColor: Color,
    icon: String,
    title: String,
    sub: String? = null,
    onClick: () -> Unit,
) {
    val c = OreachTheme.colors
    Pressable(
        Modifier.fillMaxWidth().heightIn(min = 62.dp)
            .background(if (selected) c.primaryWeak else Color.Transparent),
        scale = 1f,
        onClick = onClick,
    ) { pressed ->
        Row(
            Modifier.fillMaxWidth().background(if (pressed) c.dialogPressed else Color.Transparent)
                .padding(horizontal = 24.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(squareColor), contentAlignment = Alignment.Center) {
                PhoneIcon(icon, 14.dp, Color.White, 2.2f)
            }
            Column(Modifier.weight(1f)) {
                PText(title, PhoneType.rowTitle, if (selected) c.primary else c.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (sub != null) PText(sub, PhoneType.caption, if (selected) c.primary else c.onSurface2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                if (selected) PhoneIcon("check", 20.dp, c.primary, 2.2f)
            }
        }
    }
}

@Composable
private fun FilterPickModal(state: PhoneUiState) {
    val c = OreachTheme.colors
    PhoneDialog(onDismiss = { state.pop() }) {
        DialogTitle("筛选设备")
        Spacer(Modifier.height(10.dp))
        DialogBody {
            state.filters.forEach { (key, label, icon) ->
                val color = when (key) {
                    "all" -> c.primary
                    "official" -> c.srcOfficial
                    "server" -> c.srcServer
                    else -> c.srcTs
                }
                SpinnerOption(state.filter == key, color, if (key == "all") icon else "srv", label) {
                    state.filter = key
                    state.closeAll()
                }
            }
        }
        DialogButtons {
            PhoneButton("取消", Modifier.weight(1f), primary = false) { state.pop() }
        }
    }
}

@Composable
private fun RoutePickModal(state: PhoneUiState) {
    val c = OreachTheme.colors
    val lines = state.lines()
    val best = state.autoLine()
    PhoneDialog(wide = true, onDismiss = { state.pop() }) {
        DialogTitle("默认线路")
        DialogDesc("连接设备时默认走这条，连接前还能临时换")
        DialogBody {
            SpinnerOption(
                selected = state.isAuto(),
                squareColor = c.primary,
                icon = "bolt",
                title = "自动选择",
                sub = best?.let { "按延迟优先，当前最快：${it.name}" } ?: "登录后按延迟自动选择",
            ) {
                state.routeMode = "auto"
                state.routeId = null
            }
            OptGroup("官方服务器", if (state.officialLoggedIn) state.officialAccount else "")
            if (state.officialLoggedIn) {
                lines.filter { it.src == SourceKind.Official }.forEach { line ->
                    LineOption(state, line, !state.isAuto() && state.routeId == line.id, tag = if (state.isAuto() && state.currentLine()?.id == line.id) "自动在用" else null) {
                        state.routeMode = "manual"
                        state.routeId = line.id
                        state.toast("已切换到 ${line.name}")
                    }
                }
            } else {
                ActionOption("srv", "未登录", "登录官方账号后可选东京、大阪线路", "去登录") {
                    state.push(PhoneModal.LoginOfficial())
                }
            }

            OptGroup("我的服务器", if (state.servers.isNotEmpty()) "${state.servers.size} 台" else "")
            if (state.servers.isNotEmpty()) {
                lines.filter { it.src == SourceKind.Server }.forEach { line ->
                    LineOption(
                        state, line, !state.isAuto() && state.routeId == line.id,
                        tag = if (state.isAuto() && state.currentLine()?.id == line.id) "自动在用" else null,
                        offlineLabel = line.server?.let { state.hostOf(it.url) + " · 离线" } ?: "服务器离线",
                    ) {
                        if (line.ok) {
                            state.routeMode = "manual"
                            state.routeId = line.id
                            state.toast("已切换到 ${line.name}")
                        }
                    }
                }
            } else {
                ActionOption("plus", "还没有服务器", "粘贴 TUI 输出的两项凭证即可添加", "添加") {
                    state.push(PhoneModal.AddServer())
                }
            }

            OptGroup("Tailscale", if (state.tsLoggedIn) state.tsName else "")
            if (state.tsLoggedIn) {
                lines.filter { it.src == SourceKind.Tailscale }.forEach { line ->
                    LineOption(state, line, !state.isAuto() && state.routeId == line.id, tag = if (state.isAuto() && state.currentLine()?.id == line.id) "自动在用" else null) {
                        state.routeMode = "manual"
                        state.routeId = line.id
                        state.toast("已切换到 ${line.name}")
                    }
                }
            } else {
                ActionOption("srv", "未登录", "登录后可选点对点直连或 DERP 中转", "去登录") {
                    state.push(PhoneModal.LoginTs())
                }
            }
        }
        DialogButtons {
            PhoneButton(
                if (state.measuring) "测速中…" else "重新测速",
                Modifier.weight(1f), primary = false, enabled = !state.measuring,
            ) { state.remeasure() }
            PhoneButton("完成", Modifier.weight(1f)) { state.pop() }
        }
    }
}

@Composable
private fun OptGroup(title: String, right: String) {
    Row(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PText(title, PhoneType.caption.copy(fontWeight = FontWeight.Medium), OreachTheme.colors.onSurface2)
        PText(right, PhoneType.caption.copy(fontWeight = FontWeight.Medium), OreachTheme.colors.onSurface2)
    }
}

@Composable
private fun LineOption(
    state: PhoneUiState,
    line: PhoneLine,
    selected: Boolean,
    tag: String? = null,
    tagColor: Color? = null,
    offlineLabel: String = "服务器离线",
    onClick: () -> Unit,
) {
    val c = OreachTheme.colors
    val enabled = line.ok
    Pressable(
        Modifier.fillMaxWidth().heightIn(min = 62.dp).background(if (selected) c.primaryWeak else Color.Transparent),
        enabled = enabled,
        scale = 1f,
        onClick = onClick,
    ) { pressed ->
        Row(
            Modifier.fillMaxWidth().background(if (pressed) c.dialogPressed else Color.Transparent)
                .padding(horizontal = 24.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                Modifier.size(24.dp).clip(RoundedCornerShape(7.dp))
                    .background(if (enabled) sourceColor(line.src, c) else c.off)
                    .then(if (enabled) Modifier else Modifier.graphicsLayerAlpha(0.45f)),
                contentAlignment = Alignment.Center,
            ) {
                PhoneIcon(line.src.icon, 14.dp, Color.White, 2.2f)
            }
            Column(
                Modifier.weight(1f).then(if (enabled) Modifier else Modifier.graphicsLayerAlpha(0.45f)),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PText(
                        line.name, PhoneType.rowTitle, if (selected) c.primary else c.onSurface,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                    )
                    if (tag != null) {
                        Spacer(Modifier.width(4.dp))
                        PhoneTag(tag, tagColor ?: c.primary)
                    }
                }
                PText(
                    if (line.offline) offlineLabel else line.sub,
                    PhoneType.caption, if (selected) c.primary else c.onSurface2,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (line.ok || line.offline) {
                PhoneLatency(state.latOf(line), if (line.offline) "off" else state.level(state.latOf(line)), line.offline, state.measuring)
            }
            Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                if (selected) PhoneIcon("check", 20.dp, c.primary, 2.2f)
            }
        }
    }
}

@Composable
private fun ActionOption(icon: String, title: String, sub: String, link: String, onClick: () -> Unit) {
    val c = OreachTheme.colors
    Pressable(Modifier.fillMaxWidth().heightIn(min = 62.dp), scale = 1f, onClick = onClick) { pressed ->
        Row(
            Modifier.fillMaxWidth().background(if (pressed) c.dialogPressed else Color.Transparent)
                .padding(horizontal = 24.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(c.off), contentAlignment = Alignment.Center) {
                PhoneIcon(icon, 14.dp, Color.White, 2.2f)
            }
            Column(Modifier.weight(1f)) {
                PText(title, PhoneType.rowTitle, maxLines = 1)
                PText(sub, PhoneType.caption, c.onSurface2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            PText(link, PhoneType.label, c.primary, maxLines = 1)
        }
    }
}

@Composable
private fun ConnectRouteModal(state: PhoneUiState, modal: PhoneModal.ConnectRoute) {
    val c = OreachTheme.colors
    val device = state.devices.firstOrNull { it.id == modal.deviceId } ?: run {
        state.pop()
        return
    }
    val lines = state.lines()
    val pick = modal.pick
    val fastest = state.reachableLines(device).minByOrNull { it.base ?: Int.MAX_VALUE }
    PhoneDialog(wide = true, onDismiss = { state.pop() }) {
        DialogTitle("${modal.mode.label} · 选择线路")
        DialogDesc("${device.name} 绑定了 ${device.via.size} 个账号，下面是你已登录的线路")
        DialogBody {
            state.boundKeys(device).forEach { key ->
                val ok = state.srcOk(key)
                val keyLines = lines.filter { it.srcKey == key }
                OptGroup(
                    if (key == "official") "官方服务器" else if (key == "ts") "Tailscale" else "自有服务器",
                    if (ok) state.accountName(key) else "未登录",
                )
                if (ok && keyLines.isNotEmpty()) {
                    keyLines.forEach { line ->
                        LineOption(state, line, pick == line.id, tag = if (fastest?.id == line.id) "最快" else null, tagColor = c.good) {
                            modal.pick = line.id
                        }
                    }
                } else {
                    ActionOption(
                        "srv",
                        "未登录",
                        "这台设备也绑定了${if (key == "official") "官方服务器" else if (key == "ts") "Tailscale" else "自有服务器"}，登录后可多一条路",
                        "去登录",
                    ) {
                        when {
                            key == "official" -> state.push(PhoneModal.LoginOfficial())
                            key == "ts" -> state.push(PhoneModal.LoginTs())
                            else -> state.push(PhoneModal.AddServer())
                        }
                    }
                }
            }
        }
        DialogButtons {
            PhoneButton("取消", Modifier.weight(1f), primary = false) { state.pop() }
            PhoneButton("连接", Modifier.weight(1f), enabled = pick != null) {
                val line = pick?.let { state.line(it) }
                if (line != null) {
                    state.pop()
                    state.startConnect(device.name, device.id, mode = modal.mode, line = line, natHard = device.natHard)
                }
            }
        }
    }
}

@Composable
private fun DeviceInfoModal(state: PhoneUiState, modal: PhoneModal.DeviceInfo) {
    val c = OreachTheme.colors
    val device = state.devices.firstOrNull { it.id == modal.deviceId } ?: run {
        state.pop()
        return
    }
    PhoneDialog(onDismiss = { state.pop() }) {
        DialogTitle(device.name)
        DialogDesc("${if (device.os == DeviceOs.Windows) "Windows" else "Android"} · ${if (device.online) "在线" else device.seen ?: "离线"}")
        DialogBody {
            DialogRow(if (device.did.contains(".")) "Tailnet IP" else "设备 ID", device.did)
            DialogSection("绑定账号 ${device.via.size}")
            state.boundKeys(device).forEach { key ->
                val ok = state.srcOk(key)
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PhoneTag(
                        if (key == "official") "官方" else if (key == "ts") "TS" else {
                            state.servers.firstOrNull { "server:${it.id}" == key }?.name ?: "自有"
                        },
                        if (key == "official") c.srcOfficial else if (key == "ts") c.srcTs else c.srcServer,
                    )
                    PText(if (ok) state.accountName(key) else "未登录", PhoneType.body, if (ok) c.onSurface else c.onSurface2)
                }
            }
        }
        DialogButtons {
            PhoneButton("重命名", Modifier.weight(1f), primary = false) { state.toast("「重命名」在原型里没有展开") }
            PhoneButton("完成", Modifier.weight(1f)) { state.pop() }
        }
    }
}

@Composable
private fun ConnectModal(state: PhoneUiState, modal: PhoneModal.Connect) {
    val c = OreachTheme.colors
    val labels = modal.path.stages.toMutableList()
    if (modal.relay) labels[1] = modal.path.relayText
    labels[3] = modal.mode.last
    PhoneDialog(onDismiss = { state.pop() }) {
        DialogTitle(if (modal.done) "已连接" else if (modal.fail) "连接失败" else "正在连接")
        DialogDesc("${modal.targetName} · 经 ${modal.path.name}（${modal.path.label}）")
        Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            labels.forEachIndexed { index, label ->
                val done = modal.done || index < modal.stage
                val failed = modal.fail && index == modal.stage
                val running = !modal.done && !modal.fail && index == modal.stage
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StageDot(done, failed, running)
                    PText(
                        label,
                        PhoneType.body,
                        when {
                            failed -> c.poor
                            done || running -> c.onSurface
                            else -> c.onSurface3
                        },
                        Modifier.weight(1f),
                    )
                }
            }
        }
        if (modal.fail) {
            Box(Modifier.padding(horizontal = 24.dp, vertical = 14.dp)) {
                NoticeBox("官方线路只打洞、不中转，换自有服务器或 Tailscale 再试。", warn = true)
            }
            DialogButtons {
                PhoneButton("关闭", Modifier.weight(1f), primary = false) { state.pop() }
                PhoneButton("切换线路", Modifier.weight(1f)) { state.failSwitch(modal.deviceId, modal.mode) }
            }
        } else if (modal.done) {
            Box(Modifier.padding(horizontal = 24.dp, vertical = 14.dp)) {
                NoticeBox(
                    if (modal.mode == DeviceMode.Control || modal.mode == DeviceMode.View) {
                        "连接已建立，正在打开远端画面。"
                    } else {
                        "连接已建立。"
                    },
                )
            }
            DialogButtons {
                PhoneButton("断开", Modifier.weight(1f), primary = false) { state.pop() }
            }
        } else {
            DialogButtons {
                PhoneButton("取消", Modifier.weight(1f), primary = false) { state.pop() }
            }
        }
    }
}

@Composable
private fun StageDot(done: Boolean, failed: Boolean, running: Boolean) {
    val c = OreachTheme.colors
    Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
        if (done) {
            Box(Modifier.fillMaxSize().clip(CircleShape).background(c.good), contentAlignment = Alignment.Center) {
                PhoneIcon("check", 13.dp, Color.White, 3f)
            }
        } else if (failed) {
            Box(Modifier.fillMaxSize().clip(CircleShape).background(c.poor), contentAlignment = Alignment.Center) {
                PhoneIcon("close", 13.dp, Color.White, 3f)
            }
        } else if (running) {
            Spinner(c.primary, 22.dp)
        } else {
            Box(Modifier.fillMaxSize().border(2.dp, c.surface3, CircleShape))
        }
    }
}

@Composable
private fun AssistModal(state: PhoneUiState, modal: PhoneModal.Assist) {
    val c = OreachTheme.colors
    if (modal.stage == "lookup") {
        PhoneDialog(onDismiss = { state.pop() }) {
            DialogTitle("查找伙伴设备")
            DialogDesc(state.formatId(modal.partnerId))
            WaitingBox("正在查它登录在哪台服务器…")
            DialogButtons {
                PhoneButton("取消", Modifier.weight(1f), primary = false) { state.pop() }
            }
        }
        return
    }
    val partner = state.findPartner(modal.partnerId)
    val official = state.officialLoggedIn
    val myFedServer = state.servers.firstOrNull { it.loggedIn && it.online && it.fed }
    val planKind = when {
        partner.home == PartnerHome.Official && official -> "official"
        partner.home == PartnerHome.Official && myFedServer != null -> "fed-mine"
        partner.home == PartnerHome.Official -> "need-official"
        partner.home == PartnerHome.Fed && official -> "fed-theirs"
        else -> "need-key"
    }
    val canGo = planKind != "need-official"
    PhoneDialog(wide = true, onDismiss = { state.pop() }) {
        DialogTitle(partner.name.ifBlank { "伙伴设备" })
        Column(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            PText(state.formatId(partner.id), PhoneType.small, c.onSurface2)
            Spacer(Modifier.height(8.dp))
            PhoneTag(
                if (partner.home == PartnerHome.Official) "伙伴在官方服务器" else "伙伴在对方自建的 ${partner.server ?: ""}",
                if (partner.home == PartnerHome.Official) c.srcOfficial else c.srcServer,
            )
        }
        DialogBody {
            when (planKind) {
                "official" -> {
                    DialogSection("选择线路")
                    val officialLines = state.lines().filter { it.src == SourceKind.Official }
                    val pick = modal.pick ?: state.currentLine()?.takeIf { it.src == SourceKind.Official }?.id
                        ?: officialLines.minByOrNull { it.base ?: Int.MAX_VALUE }?.id
                    val fastest = officialLines.minByOrNull { it.base ?: Int.MAX_VALUE }
                    officialLines.forEach { line ->
                        LineOption(state, line, pick == line.id, tag = if (fastest?.id == line.id) "最快" else null, tagColor = c.good) { modal.pick = line.id }
                    }
                }
                "fed-theirs" -> {
                    PathFlow(
                        listOf(
                            Triple("你", "官方账号", false),
                            Triple("官方", "只转交申请", false),
                            Triple(partner.server ?: "", "打洞 / 中转", true),
                            Triple("伙伴", "自建账号", false),
                        ),
                    )
                    Box(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
                        NoticeBox("官方只转交连接申请，打洞和中转都由 ${partner.server} 负责。")
                    }
                    DialogSection("${partner.server} 的证书指纹（第一次连请和对方核对）")
                    FingerprintBox(state.fpGroups(partner.fp ?: ""))
                }
                "fed-mine" -> {
                    PathFlow(
                        listOf(
                            Triple("你", "自建账号", false),
                            Triple(myFedServer?.name ?: "", "打洞 / 中转", true),
                            Triple("官方", "只转交申请", false),
                            Triple("伙伴", "官方账号", false),
                        ),
                    )
                    Box(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
                        NoticeBox("官方只转交连接申请，打洞和中转都由你的 ${myFedServer?.name} 负责。")
                    }
                }
                "need-official" -> {
                    Box(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
                        NoticeBox("伙伴在官方服务器，登录官方账号或让自己的服务器接受官方转交后才能连。")
                    }
                    DialogButtons {
                        PhoneButton("去开转交", Modifier.weight(1f), primary = false) {
                            state.closeAll()
                            state.selectTab(PhoneTab.Servers)
                        }
                        PhoneButton("登录官方账号", Modifier.weight(1f)) {
                            state.push(PhoneModal.LoginOfficial())
                        }
                    }
                }
                else -> {
                    Box(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
                        NoticeBox(
                            if (partner.home == PartnerHome.Fed) "你没登录官方账号，请对方把 ${partner.server} 的地址和访问密钥发给你。"
                            else "${partner.server} 没开官方转交，请对方把它的地址和访问密钥发给你。",
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    FieldBlock("对方服务器地址") {
                        PhoneTextField(modal.url, { modal.url = it }, "https://")
                    }
                    FieldBlock("访问密钥") {
                        PhoneTextField(modal.key, { modal.key = it }, "对方在 TUI 里生成的访问密钥", mono = true)
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                        DialogLink("粘贴对方发来的凭证") {
                            modal.url = "https://zhang-vps.example.org"
                            modal.key = "mofo-ak-7Q2K9X4M3W"
                            modal.error = null
                        }
                        if (partner.home == PartnerHome.Fed) {
                            PText(" · 或 ", PhoneType.body, c.onSurface2)
                            DialogLink("登录官方账号，让官方转交") { state.push(PhoneModal.LoginOfficial()) }
                        }
                    }
                }
            }
            if (canGo) {
                Spacer(Modifier.height(14.dp))
                FieldBlock("验证码") {
                    PhoneTextField(modal.code, { modal.code = it }, "向对方要 6 位验证码", numeric = true, maxLength = 6)
                }
                ErrorText(modal.error, Modifier.padding(top = 0.dp))
                DialogButtons {
                    PhoneButton("取消", Modifier.weight(1f), primary = false) { state.pop() }
                    PhoneButton("连接", Modifier.weight(1f)) {
                        when {
                            !Regex("^\\w{6}$").matches(modal.code) -> modal.error = "验证码是 6 位"
                            planKind == "need-key" && !modal.url.startsWith("https://", ignoreCase = true) ->
                                modal.error = "对方服务器地址要以 https:// 开头"
                            planKind == "need-key" && modal.key.isBlank() -> modal.error = "请填写访问密钥"
                            else -> {
                                val path = when (planKind) {
                                    "fed-theirs" -> ConnectPath(
                                        partner.server ?: "", "对方服务器 · 官方转交", SourceKind.Server,
                                        listOf("官方服务器转交穿透申请", "${partner.server} 协调打洞", "握手与端到端加密", ""),
                                        true, "打洞失败，已由 ${partner.server} 中转",
                                    )
                                    "fed-mine" -> ConnectPath(
                                        myFedServer?.name ?: "", "你的服务器 · 官方转交", SourceKind.Server,
                                        listOf("官方服务器转交穿透申请", "${myFedServer?.name} 协调打洞", "握手与端到端加密", ""),
                                        true, "打洞失败，已由 ${myFedServer?.name} 中转",
                                    )
                                    "need-key" -> ConnectPath(
                                        partner.server ?: "", "对方服务器", SourceKind.Server,
                                        listOf("连接 ${partner.server}", "${partner.server} 协调打洞", "握手与端到端加密", ""),
                                        true, "打洞失败，已由 ${partner.server} 中转",
                                    )
                                    else -> null
                                }
                                val pickedId = modal.pick
                                    ?: if (planKind == "official") state.lines().filter { it.src == SourceKind.Official }
                                        .minByOrNull { it.base ?: Int.MAX_VALUE }?.id else null
                                val line = pickedId?.let { state.line(it) }
                                state.closeAll()
                                state.startConnect(
                                    targetName = partner.name.ifBlank { "伙伴 ${state.formatId(partner.id)}" },
                                    deviceId = null,
                                    partnerId = state.formatId(partner.id),
                                    mode = DeviceMode.Control,
                                    line = line,
                                    path = path,
                                    natHard = partner.natHard,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PathFlow(nodes: List<Triple<String, String, Boolean>>) {
    val c = OreachTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        nodes.forEachIndexed { index, node ->
            if (index > 0) PhoneIcon("chev-r", 14.dp, c.onSurface3, 2f)
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                    .background(if (node.third) c.srcServer.copy(alpha = 0.16f) else c.surface3)
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PText(
                    node.first, PhoneType.caption.copy(fontWeight = FontWeight.SemiBold),
                    if (node.third) c.srcServer else c.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                PText(node.second, PhoneType.micro, c.onSurface2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun RecentModal(state: PhoneUiState) {
    val c = OreachTheme.colors
    PhoneDialog(onDismiss = { state.pop() }) {
        DialogTitle("最近连接")
        Spacer(Modifier.height(6.dp))
        DialogBody {
            if (state.recent.isEmpty()) {
                Footnote("还没有连接记录", Modifier.fillMaxWidth(), center = true)
            } else {
                state.recent.forEachIndexed { index, entry ->
                    if (index > 0) RowDivider()
                    PhoneRow(
                        title = entry.name,
                        sub = "${if (entry.deviceId != null) "我的设备" else entry.partnerId} · ${entry.path}",
                        icon = if (entry.deviceId != null) "devices" else "assist",
                        onClick = {
                            if (entry.deviceId != null) {
                                state.closeAll()
                                if (state.visibleDevices().none { it.id == entry.deviceId }) {
                                    state.toast("这台设备绑定的账号都还没登录")
                                } else {
                                    state.selectTab(PhoneTab.Devices)
                                    state.openDevice(entry.deviceId)
                                }
                            } else {
                                state.partnerId = entry.partnerId ?: ""
                                state.closeAll()
                                state.selectTab(PhoneTab.Assist)
                            }
                        },
                    ) {
                        PText(entry.whenText, PhoneType.label, c.onSurface2)
                    }
                }
            }
        }
        DialogButtons {
            PhoneButton("关闭", Modifier.weight(1f), primary = false) { state.pop() }
        }
    }
}

@Composable
private fun FavoritesModal(state: PhoneUiState) {
    val c = OreachTheme.colors
    val current = state.normalizeId(state.partnerId)
    val canAdd = current.length >= 6 && state.favorites.none { state.normalizeId(it.id) == current }
    PhoneDialog(onDismiss = { state.pop() }) {
        DialogTitle("收藏设备")
        DialogDesc("点一下把设备 ID 填进远程协助")
        DialogBody {
            if (state.favorites.isEmpty()) {
                Footnote("还没有收藏", Modifier.fillMaxWidth(), center = true)
            } else {
                state.favorites.forEachIndexed { index, favorite ->
                    if (index > 0) RowDivider()
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 66.dp).padding(start = 18.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Box(Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(Color(0xFFF5A524)), contentAlignment = Alignment.Center) {
                            PhoneIcon("star", 17.dp, Color.White, 2f)
                        }
                        Pressable(Modifier.weight(1f), scale = 1f, onClick = {
                            state.partnerId = favorite.id
                            state.closeAll()
                        }) {
                            Column {
                                PText(favorite.name, PhoneType.rowTitle, maxLines = 1)
                                PText(favorite.id, PhoneType.small, c.onSurface2, maxLines = 1)
                            }
                        }
                        PhoneIconButton("trash", size = 34.dp, iconSize = 18.dp) {
                            state.favorites.remove(favorite)
                        }
                    }
                }
            }
        }
        DialogButtons {
            if (canAdd) {
                PhoneButton("收藏 ${state.formatId(current)}", Modifier.weight(1f), primary = false, leadingIcon = "star") {
                    val partner = state.findPartner(current)
                    state.favorites.add(FavoriteEntry(partner.name.ifBlank { "伙伴 ${state.formatId(current)}" }, state.formatId(current)))
                    state.toast("已收藏")
                }
            }
            PhoneButton("关闭", Modifier.weight(1f), primary = canAdd) { state.pop() }
        }
    }
}

@Composable
private fun SettingsModal(state: PhoneUiState) {
    val c = OreachTheme.colors
    val shown = state.shownIdentity()
    val ids = state.identities()
    val label = if (state.display == "auto" || ids.none { it.key == state.display }) "自动" else shown?.name.orEmpty()
    PhoneDialog(onDismiss = { state.pop() }) {
        DialogTitle("设置")
        Spacer(Modifier.height(8.dp))
        DialogBody {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PText("外观", PhoneType.body, modifier = Modifier.weight(1f))
                Row(Modifier.width(150.dp).clip(RoundedCornerShape(12.dp)).background(c.surface3).padding(3.dp)) {
                    listOf(false to "浅色", true to "深色").forEach { (dark, text) ->
                        val selected = state.dark == dark
                        Pressable(
                            Modifier.weight(1f).height(28.dp).clip(RoundedCornerShape(9.dp))
                                .background(if (selected) c.primary else Color.Transparent),
                            scale = 0.97f,
                            onClick = { state.dark = dark },
                        ) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                PText(text, PhoneType.caption, if (selected) Color.White else c.onSurface2)
                            }
                        }
                    }
                }
            }
            PhoneRow(
                title = "「我的」页显示",
                onClick = { state.push(PhoneModal.DisplayPick()) },
            ) {
                PText(label, PhoneType.label, c.onSurface2)
                ChevronRight()
            }
            DialogRow("线路测速", "每 4 秒自动刷新")
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PText("开机自启", PhoneType.body, modifier = Modifier.weight(1f))
                PhoneSwitch(state.autostart, onToggle = { state.autostart = !state.autostart })
            }
            DialogRow("版本", "0.2.0 · AGPL-3.0")
        }
        DialogButtons {
            PhoneButton("关闭", Modifier.weight(1f), primary = false) { state.pop() }
        }
    }
}

@Composable
private fun LicensesModal(state: PhoneUiState) {
    val c = OreachTheme.colors
    val items = listOf(
        "MoFo-Remote / 辰夕易达" to "AGPL-3.0",
        "Moonlight" to "GPLv3",
        "Sunshine" to "GPLv3",
        "miuix" to "Apache-2.0",
        "Tailscale" to "BSD-3-Clause",
    )
    PhoneDialog(onDismiss = { state.pop() }) {
        DialogTitle("开源与许可")
        DialogDesc("本项目永久免费、永久开源，保留全部上游出处与版权声明")
        DialogBody {
            items.forEach { (name, license) ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PText(name, PhoneType.body, modifier = Modifier.weight(1f))
                    PText(license, PhoneType.small, c.onSurface2)
                }
            }
        }
        DialogButtons {
            PhoneButton("关闭", Modifier.weight(1f), primary = false) { state.pop() }
        }
    }
}

@Composable
private fun HowAddModal(state: PhoneUiState) {
    val c = OreachTheme.colors
    val steps = listOf(
        "在另一台电脑或手机上安装辰夕易达",
        "登录同一个账号：官方账号、你自己的服务器或 Tailscale 都可以",
        "打开“允许远控本机”，它就会出现在“我的设备”里",
    )
    PhoneDialog(onDismiss = { state.pop() }) {
        DialogTitle("如何添加设备")
        Spacer(Modifier.height(8.dp))
        Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            steps.forEachIndexed { index, text ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(22.dp).clip(CircleShape).background(c.good), contentAlignment = Alignment.Center) {
                        PText("${index + 1}", PhoneType.caption, Color.White)
                    }
                    PText(text, PhoneType.body)
                }
            }
        }
        Box(Modifier.padding(horizontal = 24.dp, vertical = 10.dp)) {
            NoticeBox("一台设备可以同时登录多个账号，连接时挑一条快的线路就行。")
        }
        DialogButtons {
            PhoneButton("知道了", Modifier.weight(1f)) { state.pop() }
        }
    }
}

private fun Modifier.graphicsLayerAlpha(alpha: Float) = this.then(
    Modifier.graphicsLayer { this.alpha = alpha },
)
