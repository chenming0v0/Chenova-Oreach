// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.theme.dialogShape
import kotlinx.coroutines.delay
import kotlin.random.Random

@Composable
fun DesktopModalHost(model: DesktopModel) {
    val m = model.modals.lastOrNull() ?: return
    val c = OreachTheme.colors
    Box(
        Modifier.fillMaxSize().background(c.scrim).clickable { model.closeModal() },
        contentAlignment = Alignment.Center,
    ) {
        when (m) {
            is LoginPickModal -> DialogShell(model) { LoginPickContent(model) }
            is LoginOfficialModal -> DialogShell(model) { LoginOfficialContent(model, m) }
            is OfficialDetailModal -> DialogShell(model) { OfficialDetailContent(model) }
            is LoginTsModal -> DialogShell(model) { LoginTsContent(model, m) }
            is TsDetailModal -> DialogShell(model) { TsDetailContent(model) }
            is AddServerModal -> DialogShell(model) { AddServerContent(model, m) }
            is ServerDetailModal -> DialogShell(model) { ServerDetailContent(model, m) }
            is AccountModal -> DialogShell(model) { AccountContent(model) }
            is RouteModal -> DialogShell(model, 460.dp) { RouteContent(model, m) }
            is DisplayModal -> DialogShell(model) { DisplayContent(model) }
            is ConnectRouteModal -> DialogShell(model, 460.dp) { ConnectRouteContent(model, m) }
            is ConnectModal -> DialogShell(model, 460.dp) { ConnectContent(model, m) }
            is DeviceInfoModal -> DialogShell(model) { DeviceInfoContent(model, m) }
            is RenameModal -> DialogShell(model) { RenameContent(model, m) }
            is ToolsModal -> DialogShell(model) { ToolsContent(model, m) }
            is AppsModal -> DialogShell(model) { AppsContent(model, m) }
            is HowAddModal -> DialogShell(model) { HowAddContent(model) }
            is FavNewModal -> DialogShell(model) { FavNewContent(model, m) }
            is FavoritesModal -> DialogShell(model) { FavoritesContent(model) }
            is RecentModal -> DialogShell(model) { RecentContent(model) }
            is LicensesModal -> DialogShell(model) { LicensesContent(model) }
            is ConfirmModal -> DialogShell(model) { ConfirmContent(model, m) }
            is AssistModal -> DialogShell(model, 460.dp) { AssistContent(model, m) }
        }
    }
}

@Composable
fun DialogShell(model: DesktopModel, width: Dp = 420.dp, content: @Composable ColumnScope.() -> Unit) {
    val c = OreachTheme.colors
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Column(
        Modifier
            .width(width)
            .heightIn(max = 710.dp)
            .clip(dialogShape())
            .background(c.dialog)
            .clickable(source, null, onClick = {})
            .verticalScroll(rememberScrollState())
            .padding(top = 24.dp, bottom = 20.dp),
        content = content,
    )
}

@Composable
fun DialogTitle(text: String) {
    DTxt(text, modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 6.dp), size = 18.sp, weight = FontWeight.SemiBold, align = TextAlign.Center)
}

@Composable
fun DialogDesc(text: String, bottom: Dp = 16.dp) {
    DTxt(
        text,
        modifier = Modifier.fillMaxWidth().padding(start = 28.dp, end = 28.dp, top = 4.dp, bottom = bottom),
        color = OreachTheme.colors.onSurface2, size = 13.5.sp, align = TextAlign.Center,
    )
}

@Composable
fun DialogField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String = "",
    password: Boolean = false,
    mono: Boolean = false,
) {
    Column(Modifier.padding(horizontal = 24.dp, vertical = 7.dp)) {
        DTxt(label, color = OreachTheme.colors.onSurface2, size = 14.sp, modifier = Modifier.padding(bottom = 8.dp))
        DTextField(value, onChange, placeholder = placeholder, password = password, mono = mono)
    }
}

@Composable
fun ErrText(text: String?) {
    if (text != null) {
        DTxt(text, modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 7.dp), color = OreachTheme.colors.poor, size = 12.5.sp)
    }
}

@Composable
fun BtnRow(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
fun DialogRow(k: String, v: String) {
    val c = OreachTheme.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        DTxt(k, modifier = Modifier.width(72.dp), color = c.onSurface2, size = 14.sp)
        DTxt(v, modifier = Modifier.weight(1f), size = 15.sp, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun StepDots(step: Int, count: Int = 3) {
    Row(Modifier.fillMaxWidth().padding(bottom = 14.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        repeat(count) { i ->
            Box(
                Modifier
                    .padding(horizontal = 3.dp)
                    .width(if (i + 1 == step) 30.dp else 18.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (i + 1 == step) OreachTheme.colors.primary else OreachTheme.colors.surface3),
            )
        }
    }
}

@Composable
private fun MethodRow(
    icon: String,
    color: Color,
    title: String,
    sub: String,
    guideId: String? = null,
    onClick: () -> Unit,
) {
    val c = OreachTheme.colors
    DHoverBox(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 5.dp)
            .then(if (guideId != null) Modifier.guide(guideId) else Modifier),
        shape = RoundedCornerShape(18.dp),
        selectedColor = c.surface3,
        onClick = onClick,
    ) {
        Row(Modifier.fillMaxSize().background(c.surface3).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(color), contentAlignment = Alignment.Center) {
                DIcon(icon, 18.dp, Color.White, 2f)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                DTxt(title, size = 16.sp, weight = FontWeight.Medium, maxLines = 1)
                DTxt(sub, modifier = Modifier.padding(top = 3.dp), color = c.onSurface2, size = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            DIcon("chev-r", 18.dp, c.onSurface3, 1.8f)
        }
    }
}

private fun closeLoginStack(model: DesktopModel) {
    model.closeModal()
    if (model.modals.lastOrNull() is LoginPickModal) model.closeModal()
}

/* —— 登录入口 —— */
@Composable
private fun LoginPickContent(model: DesktopModel) {
    val c = OreachTheme.colors
    DialogTitle("登录")
    DialogDesc("三种方式任选，也可以都登录。", 10.dp)
    MethodRow("srv", c.srcOfficial, "官方账号", "永不收费，只做打洞", GuideTargetIds.LOGIN_OFFICIAL) { model.openModal(LoginOfficialModal()) }
    MethodRow("srv", c.srcServer, "自己的服务器", "自建默认带中继", GuideTargetIds.LOGIN_SERVER) { model.openModal(AddServerModal()) }
    MethodRow("srv", c.srcTs, "Tailscale", "不用装客户端，不占系统 VPN", GuideTargetIds.LOGIN_TS) { model.openModal(LoginTsModal()) }
    BtnRow {
        DSecondaryButton("稍后再说", Modifier.weight(1f)) { model.closeModal() }
    }
}

@Composable
private fun LoginOfficialContent(model: DesktopModel, m: LoginOfficialModal) {
    DialogTitle("登录官方服务器")
    DialogDesc("永不收费的公益后端，只做打洞，不提供中转。", 10.dp)
    DialogField("账号", m.account, { m.account = it }, "用户名或邮箱")
    DialogField("密码", m.password, { m.password = it }, "密码", password = true)
    ErrText(m.err)
    BtnRow {
        DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() }
        DPrimaryButton("登录", Modifier.weight(1f)) {
            if (m.account.isBlank() || m.password.isBlank()) m.err = "请填写账号和密码"
            else {
                model.officialLoggedIn = true
                model.officialAccount = m.account.trim()
                closeLoginStack(model)
                model.showToast("已登录官方服务器")
            }
        }
    }
    Box(Modifier.fillMaxWidth().padding(top = 14.dp), contentAlignment = Alignment.Center) {
        DTxt("注册账号", color = OreachTheme.colors.primary, size = 14.sp, weight = FontWeight.Medium, modifier = Modifier.clickable { model.showToast("请先到官网注册账号") })
    }
}

@Composable
private fun OfficialDetailContent(model: DesktopModel) {
    DialogTitle("官方服务器")
    DialogDesc("公益后端 · 日本 · 永不收费")
    Column(Modifier.fillMaxWidth()) {
        DialogRow("账号", model.officialAccount)
        DialogRow("线路", "东京 01 / 东京 02 / 大阪 01")
        DialogRow("提供", "账号、信令、打洞判定（不提供中继）")
    }
    BtnRow {
        Box(
            Modifier
                .weight(1f)
                .height(50.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(OreachTheme.colors.poor.copy(alpha = 0.14f))
                .clickable {
                    model.officialLoggedIn = false
                    model.closeModal()
                    model.showToast("已退出官方服务器")
                },
            contentAlignment = Alignment.Center,
        ) { DTxt("退出登录", color = OreachTheme.colors.poor, size = 16.sp, weight = FontWeight.Medium) }
        DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() }
    }
}

/* —— Tailscale —— */
@Composable
private fun LoginTsContent(model: DesktopModel, m: LoginTsModal) {
    LaunchedEffect(m.waiting) {
        if (m.waiting) {
            delay(1800)
            if (model.modals.lastOrNull() === m) {
                model.tsLoggedIn = true
                closeLoginStack(model)
                model.showToast("已接入 Tailnet · ${model.tsTailnet}")
            }
        }
    }
    if (m.waiting) {
        DialogTitle("等待授权")
        DialogDesc("已在浏览器打开 Tailscale 登录页，完成授权后会自动回到这里")
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp).clip(RoundedCornerShape(18.dp)).background(OreachTheme.colors.surface3).padding(18.dp, 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            DSpinner(22.dp, OreachTheme.colors.srcTs)
            Column {
                DTxt("login.tailscale.com/a/7f3k2q9d", size = 14.sp)
                DTxt("正在接入 Tailnet…", modifier = Modifier.padding(top = 2.dp), color = OreachTheme.colors.onSurface2, size = 12.5.sp)
            }
        }
        BtnRow { DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() } }
        return
    }
    DialogTitle("登录 Tailscale")
    DialogDesc("不用装 Tailscale 客户端，也不占系统 VPN。")
    MethodRow("globe", OreachTheme.colors.srcTs, "浏览器授权登录", "打开 Tailscale 登录页完成授权") { m.waiting = true }
    MethodRow("key", OreachTheme.colors.srcTs, "使用 Auth Key", "粘贴 Tailscale 管理后台生成的密钥") {
        m.keyMode = true
        m.key = "tskey-auth-kQ7xN2CNTRL-9fG3hV6pLwR8mZt"
    }
    if (m.keyMode) {
        DialogField("Auth Key", m.key, { m.key = it }, "tskey-auth-…", mono = true)
        ErrText(m.err)
    }
    BtnRow {
        DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() }
        if (m.keyMode) {
            DPrimaryButton("登录", Modifier.weight(1f)) {
                if (!m.key.startsWith("tskey-")) m.err = "Auth Key 应以 tskey- 开头"
                else {
                    model.tsLoggedIn = true
                    closeLoginStack(model)
                    model.showToast("已接入 Tailnet · ${model.tsTailnet}")
                }
            }
        }
    }
}

@Composable
private fun TsDetailContent(model: DesktopModel) {
    DialogTitle("Tailscale")
    DialogDesc("进程内 Tailnet · 不占系统 VPN")
    DialogRow("账号", model.tsName)
    DialogRow("Tailnet", model.tsTailnet)
    DialogRow("本机名", model.tsMachine)
    DialogRow("线路", "直连优先，打不通时走 DERP 中转")
    BtnRow {
        DSecondaryButton("退出登录", Modifier.weight(1f)) {
            model.tsLoggedIn = false
            model.closeModal()
            model.showToast("已退出 Tailscale")
        }
        DPrimaryButton("关闭", Modifier.weight(1f)) { model.closeModal() }
    }
}

/* —— 添加服务器 —— */
@Composable
private fun AddServerContent(model: DesktopModel, m: AddServerModal) {
    StepDots(m.step)
    when (m.step) {
        1 -> {
            DialogTitle("添加服务器")
            DialogDesc("在服务器上运行部署 TUI，把它输出的两项凭证（地址和证书指纹）粘贴到这里", 10.dp)
            DialogField("服务器地址", m.url, { m.url = it }, "https://")
            DialogField("证书指纹（SHA-256）", m.fp, { m.fp = it }, "64 位十六进制", mono = true)
            ErrText(m.err)
            BtnRow {
                DSecondaryButton("粘贴凭证", Modifier.weight(1f)) {
                    m.url = "https://home.chenming.dev:8443"
                    m.fp = "9B3C0E71A4D25F8862CE19B0D7A3F5146E8D0B29C7A1F35E4D6B8022C1E9F7A3"
                    m.err = null
                }
                DPrimaryButton("下一步", Modifier.weight(1f)) {
                    val url = m.url.trim()
                    when {
                        url.isEmpty() -> m.err = "请填写服务器地址"
                        !url.startsWith("https://", ignoreCase = true) -> m.err = "只支持 https:// 地址，明文 http 连接会被拒绝"
                        model.fpGroups(m.fp).joinToString("").length != 64 -> m.err = "指纹应为 64 位十六进制（SHA-256）"
                        else -> {
                            m.url = url
                            if (m.name.isBlank()) m.name = if (url == "https://home.chenming.dev:8443") "home-relay" else model.hostOf(url).substringBefore(":").substringBefore(".")
                            m.step = 2
                            m.err = null
                        }
                    }
                }
            }
        }
        2 -> {
            DialogTitle("核对证书指纹")
            DialogDesc("请与 TUI 输出逐段核对，一致才信任。")
            Box(Modifier.padding(horizontal = 24.dp).padding(bottom = 10.dp)) {
                DFingerprint(m.fp)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                DIcon("shield", 18.dp, OreachTheme.colors.onSurface2, 1.8f)
                Spacer(Modifier.width(6.dp))
                DTxt(model.hostOf(m.url), color = OreachTheme.colors.onSurface2, size = 14.sp)
            }
            BtnRow {
                DSecondaryButton("返回", Modifier.weight(1f)) { m.step = 1; m.err = null }
                DPrimaryButton("信任并继续", Modifier.weight(1f)) { m.step = 3; m.err = null }
            }
        }
        else -> {
            DialogTitle("登录 ${model.hostOf(m.url)}")
            DialogDesc("账号只存在你自己的服务器上，数据不经过官方后端", 10.dp)
            DialogField("名称", m.name, { m.name = it }, "部署时在 TUI 里填的名字")
            DialogField("密码", m.pwd, { m.pwd = it }, "TUI 部署时设置的密码", password = true)
            ErrText(m.err)
            BtnRow {
                DSecondaryButton("返回", Modifier.weight(1f)) { m.step = 2; m.err = null }
                DPrimaryButton("登录", Modifier.weight(1f)) {
                    if (m.name.isBlank() || m.pwd.isBlank()) m.err = "请填写名称和密码"
                    else {
                        val server = DesktopServer(
                            id = "u" + model.nowMillis + Random.nextInt(1000),
                            name = m.name.trim(), url = m.url, fp = model.fpGroups(m.fp).joinToString(""),
                            loggedIn = true, online = true, relay = true, fed = false,
                            base = 22 + Random.nextInt(30),
                        )
                        model.servers += server
                        closeLoginStack(model)
                        model.showToast("已添加 ${server.name}")
                    }
                }
            }
        }
    }
}

@Composable
private fun ServerDetailContent(model: DesktopModel, m: ServerDetailModal) {
    val c = OreachTheme.colors
    val s = model.servers.firstOrNull { it.id == m.serverId } ?: return
    val line = model.line("srv-" + s.id)
    DialogTitle(s.name)
    DialogDesc("自有服务器 · ${if (s.relay) "打洞 + 中继" else "仅打洞"}${if (s.loggedIn) "" else " · 未登录"}")
    Column(Modifier.fillMaxWidth()) {
        DialogRow("地址", s.url)
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            DTxt("延迟", modifier = Modifier.width(72.dp), color = c.onSurface2, size = 14.sp)
            if (s.loggedIn && line != null) DLatency(model, line) else DTxt("未登录", size = 15.sp)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.Top) {
            DTxt("证书指纹", modifier = Modifier.width(72.dp), color = c.onSurface2, size = 14.sp, lineHeight = 21.sp)
            DTxt(
                model.fpGroups(s.fp).joinToString(" "),
                modifier = Modifier.weight(1f),
                size = 13.sp, family = androidx.compose.ui.text.font.FontFamily.Monospace, lineHeight = 21.sp,
            )
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            DTxt("官方转交", modifier = Modifier.width(72.dp), color = c.onSurface2, size = 14.sp)
            Column(Modifier.weight(1f)) {
                DTxt("接受官方转交的穿透申请", size = 14.sp)
                DTxt("开启后，只登录官方账号的伙伴也能连过来。", modifier = Modifier.padding(top = 3.dp), color = c.onSurface2, size = 12.5.sp)
            }
            DSwitch(s.fed, onChange = { on ->
                val i = model.servers.indexOfFirst { it.id == s.id }
                if (i >= 0) model.servers[i] = model.servers[i].copy(fed = on)
                model.showToast(if (on) "${s.name} 已接受官方转交" else "${s.name} 不再接受官方转交")
            })
        }
    }
    if (s.loggedIn && s.online) {
        BtnRow {
            DPrimaryButton("设为默认线路", Modifier.weight(1f)) {
                model.routeMode = "manual"
                model.routeId = "srv-" + s.id
                model.closeModal()
                model.showToast("已切换到 ${s.name}")
            }
        }
    } else if (!s.loggedIn) {
        BtnRow {
            DPrimaryButton("登录这台服务器", Modifier.weight(1f)) {
                val i = model.servers.indexOfFirst { it.id == s.id }
                if (i >= 0) model.servers[i] = model.servers[i].copy(loggedIn = true)
                model.closeModal()
                model.showToast("已登录")
            }
        }
    }
    BtnRow {
        DSecondaryButton("删除服务器", Modifier.weight(1f)) { model.removeServer(s.id) }
        DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() }
    }
}

/* —— 我的账号 —— */
@Composable
private fun AccountContent(model: DesktopModel) {
    val c = OreachTheme.colors
    val ids = model.identities()
    val shown = model.shownIdentity()
    DialogTitle("我的账号")
    DialogDesc("「我的」页默认按 官方服务器 > 自有服务器 > Tailscale 显示")
    DTxt("已登录 ${ids.size}", modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp), color = c.onSurface2, size = 12.5.sp, weight = FontWeight.Medium)
    Column(Modifier.fillMaxWidth().guide(GuideTargetIds.ACCOUNT_ROWS)) {
        ids.forEach { id ->
            val color = when (id.kind) { "official" -> c.srcOfficial; "server" -> c.srcServer; else -> c.srcTs }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.size(22.dp).clip(RoundedCornerShape(7.dp)).background(color), contentAlignment = Alignment.Center) {
                    DIcon("srv", 12.dp, Color.White, 2f)
                }
                Column(Modifier.weight(1f)) {
                    DTxt(id.name, size = 15.sp, weight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    DTxt(id.label + (id.extra?.let { " · $it" } ?: ""), modifier = Modifier.padding(top = 3.dp), color = c.onSurface2, size = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (shown != null && shown.key == id.key) DTag("显示中", c.primary)
            }
        }
    }
    DHoverBox(
        Modifier.fillMaxWidth().guide(GuideTargetIds.ACCOUNT_DISPLAY).padding(horizontal = 8.dp, vertical = 8.dp),
        shape = RoundedCornerShape(10.dp),
        onClick = { model.openModal(DisplayModal()) },
    ) {
        Row(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            DTxt("在「我的」页显示", modifier = Modifier.weight(1f), size = 15.sp)
            DTxt(if (model.displayKey == null || shown == null) "自动" else shown.name, color = c.onSurface2, size = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.width(6.dp))
            DIcon("chev-r", 18.dp, c.onSurface3, 1.8f)
        }
    }
    BtnRow {
        DSecondaryButton("管理登录", Modifier.weight(1f)) {
            model.closeAllModals()
            model.view = DesktopView.Servers
        }
        DPrimaryButton("完成", Modifier.weight(1f)) { model.closeModal() }
    }
    Box(Modifier.fillMaxWidth().padding(top = 14.dp), contentAlignment = Alignment.Center) {
        DTxt("退出全部登录", color = c.poor, size = 14.sp, modifier = Modifier.clickable { model.logoutAll() })
    }
}

/* —— 默认线路 —— */
@Composable
private fun RouteContent(model: DesktopModel, m: RouteModal) {
    val c = OreachTheme.colors
    val lines = model.lines()
    val cur = model.currentLine()
    val auto = model.isAuto()
    val best = model.autoLine()
    DialogTitle("默认线路")
    DialogDesc("连接设备时默认走这条，连接前还能临时换", 4.dp)
    Column(Modifier.fillMaxWidth()) {
        RouteAutoRow(model, selected = auto, best = best, guideId = GuideTargetIds.ROUTE_AUTO)
        RouteGroup("官方服务器", if (model.officialLoggedIn) model.officialAccount else "", GuideTargetIds.ROUTE_OFFICIAL) {
            if (model.officialLoggedIn) {
                lines.filter { it.src == "official" }.forEach { l -> RouteLineRow(model, l, selected = !auto && cur?.id == l.id, inUse = auto && cur?.id == l.id) }
            } else {
                RouteLoginPrompt("未登录", "登录官方账号后可选东京、大阪线路", "去登录") { model.openModal(LoginOfficialModal()) }
            }
        }
        RouteGroup("我的服务器", if (model.servers.isEmpty()) "" else "${model.servers.size} 台", GuideTargetIds.ROUTE_SERVER) {
            if (model.servers.isEmpty()) {
                RouteLoginPrompt("还没有服务器", "粘贴 TUI 输出的两项凭证即可添加", "添加") { model.openModal(AddServerModal()) }
            } else {
                lines.filter { it.src == "server" }.forEach { l -> RouteLineRow(model, l, selected = !auto && cur?.id == l.id, inUse = auto && cur?.id == l.id) }
            }
        }
        RouteGroup("Tailscale", if (model.tsLoggedIn) model.tsName else "", GuideTargetIds.ROUTE_TS) {
            if (model.tsLoggedIn) {
                lines.filter { it.src == "ts" }.forEach { l -> RouteLineRow(model, l, selected = !auto && cur?.id == l.id, inUse = auto && cur?.id == l.id) }
            } else {
                RouteLoginPrompt("未登录", "登录后可选点对点直连或 DERP 中转", "去登录") { model.openModal(LoginTsModal()) }
            }
        }
    }
    LaunchedEffect(m.measuring) {
        if (m.measuring) {
            delay(1300)
            m.measuring = false
            model.showToast("测速完成")
        }
    }
    BtnRow {
        DSecondaryButton(if (m.measuring) "测速中…" else "重新测速", Modifier.weight(1f), enabled = !m.measuring) { m.measuring = true }
        DPrimaryButton("完成", Modifier.weight(1f)) { model.closeModal() }
    }
}

@Composable
private fun RouteGroup(title: String, right: String, guideId: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val c = OreachTheme.colors
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        DTxt(title, color = c.onSurface2, size = 12.5.sp, weight = FontWeight.Medium)
        Spacer(Modifier.weight(1f))
        DTxt(right, color = c.onSurface2, size = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Column(Modifier.fillMaxWidth().then(if (guideId != null) Modifier.guide(guideId) else Modifier), content = content)
}

@Composable
private fun RouteAutoRow(model: DesktopModel, selected: Boolean, best: DesktopLine?, guideId: String? = null) {
    val c = OreachTheme.colors
    DHoverBox(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 62.dp)
            .then(if (guideId != null) Modifier.guide(guideId) else Modifier),
        shape = RoundedCornerShape(0.dp),
        selected = selected,
        selectedColor = c.primary.copy(alpha = 0.12f),
        onClick = { model.routeMode = "auto"; model.routeId = null },
    ) {
        Row(Modifier.fillMaxSize().background(if (selected) c.primary.copy(alpha = 0.12f) else Color.Transparent).padding(horizontal = 24.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(c.primary), contentAlignment = Alignment.Center) { DIcon("bolt", 14.dp, Color.White, 2.2f) }
            Column(Modifier.weight(1f)) {
                DTxt("自动选择", color = if (selected) c.primary else c.onSurface, size = 16.sp, weight = FontWeight.Medium)
                DTxt(if (best != null) "按延迟优先，当前最快：${best.name}" else "登录后按延迟自动选择", modifier = Modifier.padding(top = 2.dp), color = if (selected) c.primary else c.onSurface2, size = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (selected) DIcon("check", 20.dp, c.primary, 2.2f)
        }
    }
}

@Composable
fun RouteLineRow(model: DesktopModel, l: DesktopLine, selected: Boolean, inUse: Boolean) {
    val c = OreachTheme.colors
    val srcColor = when (l.src) { "official" -> c.srcOfficial; "server" -> c.srcServer; else -> c.srcTs }
    DHoverBox(
        Modifier.fillMaxWidth().heightIn(min = 62.dp),
        shape = RoundedCornerShape(0.dp),
        selected = selected,
        selectedColor = c.primary.copy(alpha = 0.12f),
        enabled = l.ok,
        onClick = if (l.ok) {
            {
                model.routeMode = "manual"
                model.routeId = l.id
                model.showToast("已切换到 ${l.name}")
            }
        } else null,
    ) {
        Row(Modifier.fillMaxSize().background(if (selected) c.primary.copy(alpha = 0.12f) else Color.Transparent).padding(horizontal = 24.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(if (l.ok) srcColor else c.off), contentAlignment = Alignment.Center) {
                DIcon("srv", 14.dp, Color.White, 2.2f)
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DTxt(l.name, color = if (l.ok) (if (selected) c.primary else c.onSurface) else c.onSurface3, size = 16.sp, weight = FontWeight.Medium, maxLines = 1)
                    if (inUse) {
                        Spacer(Modifier.width(6.dp))
                        DTag("自动在用", c.primary)
                    }
                }
                DTxt(
                    if (l.offline) "${model.hostOf(l.serverId?.let { model.serverOf(it)?.url } ?: "")} · 离线" else l.sub,
                    modifier = Modifier.padding(top = 2.dp),
                    color = if (selected) c.primary else c.onSurface2, size = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (l.ok) {
                DLatency(model, l)
            }
            if (selected) DIcon("check", 20.dp, c.primary, 2.2f)
        }
    }
}

@Composable
private fun RouteLoginPrompt(title: String, sub: String, link: String, onClick: () -> Unit) {
    val c = OreachTheme.colors
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(c.off)) {}
        Column(Modifier.weight(1f)) {
            DTxt(title, size = 16.sp, weight = FontWeight.Medium)
            DTxt(sub, modifier = Modifier.padding(top = 2.dp), color = c.onSurface2, size = 12.5.sp)
        }
        DTxt(link, color = c.primary, size = 14.sp, weight = FontWeight.Medium)
    }
}

/* —— 显示身份 —— */
@Composable
private fun DisplayContent(model: DesktopModel) {
    val c = OreachTheme.colors
    val ids = model.identities()
    val auto = ids.firstOrNull()
    val value = if (model.displayKey != null && ids.any { it.key == model.displayKey }) model.displayKey else null
    DialogTitle("「我的」页显示")
    DialogDesc("登录多个身份时，选择头部显示哪一个")
    Column(Modifier.fillMaxWidth()) {
        DisplayOption("自动", "官方服务器 > 自有服务器 > Tailscale" + (auto?.let { "（现在是 ${it.name}）" } ?: ""), null, value == null, c.primary) {
            model.displayKey = null
            model.closeModal()
        }
        ids.forEach { id ->
            val color = when (id.kind) { "official" -> c.srcOfficial; "server" -> c.srcServer; else -> c.srcTs }
            DisplayOption("${id.label} · ${id.name}", "", id.kind, value == id.key, color) {
                model.displayKey = id.key
                model.closeModal()
            }
        }
    }
    BtnRow { DSecondaryButton("确定", Modifier.weight(1f)) { model.closeModal() } }
}

@Composable
private fun DisplayOption(title: String, sub: String, kind: String?, selected: Boolean, color: Color, onClick: () -> Unit) {
    val c = OreachTheme.colors
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).background(if (selected) c.primary.copy(alpha = 0.12f) else Color.Transparent).padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(color), contentAlignment = Alignment.Center) {
            DIcon(if (kind == null) "bolt" else "srv", 14.dp, Color.White, 2.2f)
        }
        Column(Modifier.weight(1f)) {
            DTxt(title, color = if (selected) c.primary else c.onSurface, size = 16.sp, weight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub.isNotEmpty()) DTxt(sub, modifier = Modifier.padding(top = 2.dp), color = c.onSurface2, size = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (selected) DIcon("check", 20.dp, c.primary, 2.2f)
    }
}

/* —— 设备信息 —— */
@Composable
private fun DeviceInfoContent(model: DesktopModel, m: DeviceInfoModal) {
    val c = OreachTheme.colors
    val d = model.device(m.deviceId) ?: return
    DialogTitle(d.name)
    DialogDesc("${if (d.os == "win") "Windows" else "Android"} · ${if (d.online) "在线" else (d.seen ?: "离线")}")
    DialogRow(if (d.did.contains(".")) "Tailnet IP" else "设备 ID", d.did)
    DTxt("绑定账号 ${d.via.size}", modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 6.dp), color = c.onSurface2, size = 12.5.sp, weight = FontWeight.Medium)
    model.boundKeys(d).forEach { key ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                key == "official" -> DTag("官方", c.srcOfficial)
                key == "ts" -> DTag("TS", c.srcTs)
                else -> DTag(model.servers.firstOrNull { "server:" + it.id == key }?.name ?: "自有", c.srcServer)
            }
            DTxt(if (model.srcOk(key)) model.accountName(key) else "未登录", color = if (model.srcOk(key)) c.onSurface else c.onSurface2, size = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    BtnRow {
        DSecondaryButton("重命名", Modifier.weight(1f)) { model.openModal(RenameModal(d.id, d.name)) }
        DPrimaryButton("完成", Modifier.weight(1f)) { model.closeModal() }
    }
}

@Composable
private fun RenameContent(model: DesktopModel, m: RenameModal) {
    DialogTitle("重命名")
    DialogDesc("只改这台设备在你这里的显示名称")
    DialogField("名称", m.value, { m.value = it }, "设备名称")
    BtnRow {
        DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() }
        DPrimaryButton("保存", Modifier.weight(1f)) {
            if (m.value.isBlank()) model.showToast("名称不能为空")
            else {
                model.renameDevice(m.deviceId, m.value)
                model.closeModal()
                model.showToast("已重命名")
            }
        }
    }
}

/* —— 更多工具 —— */
@Composable
private fun ToolsContent(model: DesktopModel, m: ToolsModal) {
    val c = OreachTheme.colors
    val d = model.device(m.deviceId) ?: return
    DialogTitle("更多工具")
    DialogDesc(d.name)
    val tools = listOf(
        Triple("files", "folder", "文件传输"), Triple("term", "terminal", "终端"), Triple("restart", "restart", "重启"),
        Triple("port", "port", "端口映射"), Triple("view", "play", "观看模式"), Triple("wake", "power", "远程开机"),
        Triple("shutdown", "power", "关机"),
    )
    Column(Modifier.fillMaxWidth()) {
        tools.forEach { (key, icon, label) ->
            val enabled = if (key == "wake") !d.online else d.online
            DHoverBox(Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(8.dp), enabled = enabled, onClick = if (enabled) {
                {
                    when (key) {
                        "files", "term", "view" -> { model.closeModal(); model.openModal(ConnectRouteModal(d.id, key, model.defaultPick(d))) }
                        "restart" -> model.showToast("「重启」暂未开放")
                        "port" -> model.showToast("「端口映射」暂未开放")
                        "wake" -> model.showToast("「远程开机」暂未开放")
                        else -> model.showToast("「关机」暂未开放")
                    }
                }
            } else null) {
                Row(Modifier.fillMaxSize().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) { DIcon(icon, 22.dp, if (enabled) c.onSurface else c.onSurface3, 1.7f) }
                    Spacer(Modifier.width(12.dp))
                    DTxt(label, modifier = Modifier.weight(1f), color = if (enabled) c.onSurface else c.onSurface3, size = 16.sp)
                    DIcon("chev-r", 18.dp, c.onSurface3, 1.8f)
                }
            }
        }
    }
    BtnRow { DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() } }
}

/* —— 快速启动应用 —— */
@Composable
private fun AppsContent(model: DesktopModel, m: AppsModal) {
    val c = OreachTheme.colors
    val have = model.apps[m.deviceId] ?: emptyList()
    val all = listOf("VS Code", "Steam", "浏览器", "文件管理器", "终端", "记事本", "画图")
    DialogTitle("选择要添加的快速启动应用")
    DialogDesc("共 ${all.size} 个应用可添加", 6.dp)
    Column(Modifier.fillMaxWidth()) {
        all.forEach { app ->
            val exists = app in have
            val on = exists || app in m.selected
            DHoverBox(Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(8.dp), enabled = !exists, onClick = if (!exists) {
                { m.selected = if (app in m.selected) m.selected - app else m.selected + app }
            } else null) {
                Row(Modifier.fillMaxSize().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    DAppIcon(app, 32.dp)
                    Spacer(Modifier.width(12.dp))
                    DTxt(app, modifier = Modifier.weight(1f), color = if (exists) c.onSurface3 else c.onSurface, size = 16.sp)
                    DCheck(on)
                }
            }
        }
    }
    BtnRow {
        DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() }
        DPrimaryButton("添加", Modifier.weight(1f), enabled = m.selected.isNotEmpty()) {
            model.apps[m.deviceId] = have + m.selected
            model.closeModal()
        }
    }
}

/* —— 如何添加设备 —— */
@Composable
private fun HowAddContent(model: DesktopModel) {
    val c = OreachTheme.colors
    DialogTitle("如何添加设备")
    Spacer(Modifier.height(8.dp))
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        listOf(
            "在另一台电脑或手机上安装辰夕易达",
            "登录同一个账号：官方账号、你自己的服务器或 Tailscale 都可以",
            "打开“允许远控本机”，它就会出现在“我的设备”里",
        ).forEachIndexed { i, text ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(22.dp).clip(RoundedCornerShape(11.dp)).background(c.good), contentAlignment = Alignment.Center) {
                    DTxt("${i + 1}", color = Color.White, size = 13.sp, weight = FontWeight.Medium)
                }
                DTxt(text, size = 15.sp)
            }
        }
    }
    Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp).clip(RoundedCornerShape(14.dp)).background(c.surface3).padding(14.dp, 12.dp)) {
        DTxt("一台设备可以同时登录多个账号，连接时挑一条快的线路就行。", color = c.onSurface2, size = 13.sp)
    }
    BtnRow { DPrimaryButton("知道了", Modifier.weight(1f)) { model.closeModal() } }
}

/* —— 添加收藏 —— */
@Composable
private fun FavNewContent(model: DesktopModel, m: FavNewModal) {
    DialogTitle("添加收藏设备")
    Spacer(Modifier.height(12.dp))
    DialogField("伙伴的设备 ID", m.id, { m.id = it }, "请输入设备 ID")
    DialogField("设备验证码（可选）", m.code, { m.code = it }, "请输入设备验证码")
    DialogField("备注名称（可选）", m.name, { m.name = it }, "请输入名称")
    ErrText(m.err)
    BtnRow {
        DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() }
        DPrimaryButton("添加", Modifier.weight(1f)) {
            val id = model.fmtId(m.id)
            if (id.filter { !it.isWhitespace() }.length < 6) m.err = "请填写伙伴的设备 ID"
            else {
                model.favorites += FavoriteEntry(m.name.trim().ifEmpty { "伙伴 $id" }, id)
                model.closeModal()
                model.showToast("已收藏")
            }
        }
    }
}

@Composable
private fun FavoritesContent(model: DesktopModel) {
    val c = OreachTheme.colors
    val cur = model.fmtId(model.partnerId)
    val canAdd = cur.filter { !it.isWhitespace() }.length >= 6 && model.favorites.none { it.id == cur }
    DialogTitle("收藏设备")
    DialogDesc("点一下把设备 ID 填进远程协助")
    Column(Modifier.fillMaxWidth()) {
        if (model.favorites.isEmpty()) {
            DTxt("还没有收藏", modifier = Modifier.fillMaxWidth().padding(24.dp), color = c.onSurface2, size = 13.sp, align = TextAlign.Center)
        } else {
            model.favorites.forEachIndexed { index, f ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(Color(0xFFF5A524)), contentAlignment = Alignment.Center) { DIcon("star", 17.dp, Color.White, 2f) }
                    Column(Modifier.weight(1f).clickable {
                        model.partnerId = f.id
                        model.closeAllModals()
                        model.view = DesktopView.Assist
                    }) {
                        DTxt(f.name, size = 16.sp, weight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        DTxt(f.id, modifier = Modifier.padding(top = 2.dp), color = c.onSurface2, size = 13.sp)
                    }
                    DIconButton("trash", onClick = { model.favorites.removeAt(index) }, iconSize = 18.dp, tint = c.onSurface2)
                }
            }
        }
    }
    BtnRow {
        if (canAdd) DSecondaryButton("收藏 $cur", Modifier.weight(1f)) {
            model.favorites += FavoriteEntry("伙伴 $cur", cur)
            model.showToast("已收藏")
        }
        DPrimaryButton("关闭", Modifier.weight(1f)) { model.closeModal() }
    }
}

/* —— 最近连接 —— */
@Composable
private fun RecentContent(model: DesktopModel) {
    val c = OreachTheme.colors
    DialogTitle("最近连接")
    Spacer(Modifier.height(6.dp))
    Column(Modifier.fillMaxWidth()) {
        model.recent.forEach { r ->
            DHoverBox(Modifier.fillMaxWidth().heightIn(min = 60.dp), shape = RoundedCornerShape(8.dp), onClick = {
                model.closeAllModals()
                if (r.deviceId != null) {
                    if (model.visibleDevices().any { it.id == r.deviceId }) model.view = DesktopView.Device(r.deviceId)
                    else model.showToast("这台设备绑定的账号都还没登录")
                } else {
                    model.partnerId = r.partnerId ?: ""
                    model.view = DesktopView.Assist
                }
            }) {
                Row(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(c.surface3), contentAlignment = Alignment.Center) {
                        DIcon(if (r.deviceId != null) "devices" else "assist", 18.dp, c.onSurface, 1.8f)
                    }
                    Column(Modifier.weight(1f)) {
                        DTxt(r.name, size = 16.sp, weight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        DTxt((if (r.deviceId != null) "我的设备" else (r.partnerId ?: "")) + " · ${r.path}", modifier = Modifier.padding(top = 2.dp), color = c.onSurface2, size = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    DTxt(r.whenText, color = c.onSurface2, size = 13.sp)
                }
            }
        }
    }
    BtnRow { DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() } }
}

/* —— 开源许可 —— */
@Composable
private fun LicensesContent(model: DesktopModel) {
    DialogTitle("开源与许可")
    DialogDesc("本项目永久免费、永久开源，保留全部上游出处与版权声明")
    Column(Modifier.fillMaxWidth()) {
        listOf(
            "MoFo-Remote / 辰夕易达" to "AGPL-3.0",
            "Moonlight" to "GPLv3",
            "Sunshine" to "GPLv3",
            "miuix" to "Apache-2.0",
            "Tailscale" to "BSD-3-Clause",
        ).forEach { (name, license) ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                DTxt(name, modifier = Modifier.weight(1f), size = 15.sp)
                DTxt(license, color = OreachTheme.colors.onSurface2, size = 14.sp)
            }
        }
    }
    BtnRow { DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() } }
}

@Composable
private fun ConfirmContent(model: DesktopModel, m: ConfirmModal) {
    DialogTitle(m.title)
    DialogDesc(m.desc)
    BtnRow {
        DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() }
        if (m.danger) {
            Box(
                Modifier.weight(1f).height(50.dp).clip(RoundedCornerShape(16.dp)).background(OreachTheme.colors.poor.copy(alpha = 0.14f)).clickable {
                    model.closeModal()
                    m.onOk()
                },
                contentAlignment = Alignment.Center,
            ) { DTxt(m.okText, color = OreachTheme.colors.poor, size = 16.sp, weight = FontWeight.Medium) }
        } else {
            DPrimaryButton(m.okText, Modifier.weight(1f)) { model.closeModal(); m.onOk() }
        }
    }
}

