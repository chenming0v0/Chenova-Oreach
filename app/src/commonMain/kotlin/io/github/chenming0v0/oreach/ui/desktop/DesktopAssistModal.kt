// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import kotlinx.coroutines.delay

fun openAssist(model: DesktopModel, rawId: String) {
    val id = model.fmtId(rawId)
    if (id.filter { !it.isWhitespace() }.length < 6) {
        model.showToast("请填写伙伴的设备 ID")
        return
    }
    model.partnerId = id
    model.openModal(AssistModal(id))
}

private fun partnerOf(model: DesktopModel, rawId: String): PartnerInfo {
    val id = rawId.filter { !it.isWhitespace() }
    return when (id) {
        "482913557" -> PartnerInfo("482 913 557", "official", "老爸的电脑")
        "715203846" -> PartnerInfo(
            "715 203 846", "fed", "小李的台式机", true, "li-home",
            "3D7A0C91E4B2586F1A9C03DE7B8245F6C0E19A3B7D5F2C8E4A6B1D09F3C7E258",
        )
        "306559120" -> PartnerInfo("306 559 120", "private", "工作室主机", false, "zhang-vps")
        else -> PartnerInfo(model.fmtId(rawId), "official", "")
    }
}

@Composable
fun AssistContent(model: DesktopModel, m: AssistModal) {
    LaunchedEffect(m) {
        if (m.stage == "lookup") {
            delay(700)
            if (model.modals.lastOrNull() === m) m.stage = "ready"
        }
    }
    if (m.stage == "lookup") {
        DialogTitle("查找伙伴设备")
        DialogDesc(model.fmtId(m.id))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp).clip(RoundedCornerShape(18.dp)).background(OreachTheme.colors.surface3).padding(horizontal = 16.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            DSpinner(22.dp, OreachTheme.colors.primary)
            DTxt("正在查它登录在哪台服务器…", size = 14.sp)
        }
        BtnRow { DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() } }
        return
    }
    val c = OreachTheme.colors
    val p = partnerOf(model, m.id)
    val plan = model.partnerPlan(p)
    val homeTag = if (p.home == "official") {
        DTag("伙伴在官方服务器", c.srcOfficial)
    } else {
        DTag("伙伴在对方自建的 ${p.server}", c.srcServer)
    }
    DialogTitle(if (p.name.isNotEmpty()) p.name else "伙伴设备")
    DTxt(model.fmtId(p.id), modifier = Modifier.fillMaxWidth().padding(top = 2.dp), color = c.onSurface2, size = 13.5.sp, align = androidx.compose.ui.text.style.TextAlign.Center)
    Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp), horizontalArrangement = Arrangement.Center) { homeTag }
    Column(Modifier.fillMaxWidth()) {
        when (plan) {
            "official" -> {
                val lines = model.lines().filter { it.src == "official" && it.ok }
                val pick = m.pick ?: lines.minByOrNull { it.base ?: Int.MAX_VALUE }?.id
                DTxt("选择线路", modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp), color = c.onSurface2, size = 12.5.sp, weight = FontWeight.Medium)
                lines.forEach { l -> AssistLineRow(model, l, l.id == pick) { m.pick = l.id } }
            }
            "fed-theirs" -> {
                PathFlow(listOf("你" to "官方账号", "官方" to "只转交申请", p.server to "打洞 / 中转", "伙伴" to "自建账号"), highlight = 2)
                NoticeBox("官方只转交连接申请，打洞和中转都由 ${p.server} 负责。")
                DTxt("${p.server} 的证书指纹（第一次连请和对方核对）", modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 6.dp), color = c.onSurface2, size = 12.5.sp)
                Box(Modifier.padding(horizontal = 24.dp)) { DFingerprint(p.fp) }
            }
            "fed-mine" -> {
                val mine = model.myFedServer()
                val name = mine?.name ?: ""
                PathFlow(listOf("你" to "自建账号", name to "打洞 / 中转", "官方" to "只转交申请", "伙伴" to "官方账号"), highlight = 1)
                NoticeBox("官方只转交连接申请，打洞和中转都由你的 $name 负责。")
            }
            "need-official" -> {
                NoticeBox("伙伴在官方服务器，登录官方账号或让自己的服务器接受官方转交后才能连。")
                Spacer(Modifier.padding(top = 6.dp))
                BtnRow {
                    DSecondaryButton("去开转交", Modifier.weight(1f)) {
                        model.closeAllModals()
                        model.view = DesktopView.Servers
                    }
                    DPrimaryButton("登录官方账号", Modifier.weight(1f)) { model.openModal(LoginOfficialModal()) }
                }
            }
            else -> {
                NoticeBox(
                    if (p.home == "fed") "你没登录官方账号，请对方把 ${p.server} 的地址和访问密钥发给你。"
                    else "${p.server} 没开官方转交，请对方把它的地址和访问密钥发给你。",
                )
                Spacer(Modifier.padding(top = 8.dp))
                DialogField("对方服务器地址", m.url, { m.url = it }, "https://")
                DialogField("访问密钥", m.key, { m.key = it }, "对方在 TUI 里生成的访问密钥", mono = true)
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    DTxt("粘贴对方发来的凭证", color = c.primary, size = 14.sp, modifier = Modifier.clickable {
                        m.url = "https://zhang-vps.example.org"
                        m.key = "mofo-ak-7Q2K9X4M3W"
                        m.err = null
                    })
                    if (p.home == "fed") {
                        DTxt(" · 或 ", color = c.onSurface2, size = 14.sp)
                        DTxt("登录官方账号，让官方转交", color = c.primary, size = 14.sp, modifier = Modifier.clickable { model.openModal(LoginOfficialModal()) })
                    }
                }
            }
        }
        if (plan != "need-official") {
            Spacer(Modifier.padding(top = 6.dp))
            DialogField("验证码", m.code, { m.code = it }, "向对方要 6 位验证码", mono = true)
            ErrText(m.err)
        }
    }
    if (plan != "need-official") {
        BtnRow {
            DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() }
            DPrimaryButton("连接", Modifier.weight(1f)) {
                if (!Regex("^\\w{6}$").matches(m.code)) {
                    m.err = "验证码是 6 位"
                } else {
                    val target = ConnectTarget(p.name.ifEmpty { "伙伴 " + model.fmtId(p.id) }, natHard = p.natHard, partnerId = model.fmtId(p.id))
                    when (plan) {
                        "official" -> {
                            val lines = model.lines().filter { it.src == "official" && it.ok }
                            val line = model.line(m.pick) ?: lines.minByOrNull { it.base ?: Int.MAX_VALUE }
                            if (line != null) {
                                model.closeAllModals()
                                model.startConnect(target, line, "control")
                            }
                        }
                        "fed-theirs" -> {
                            val path = relayPath(p.server, "对方服务器 · 官方转交", "官方服务器转交穿透申请")
                            model.closeAllModals()
                            model.startConnect(target, null, "control", path)
                        }
                        "fed-mine" -> {
                            val name = model.myFedServer()?.name ?: ""
                            val path = relayPath(name, "你的服务器 · 官方转交", "官方服务器转交穿透申请")
                            model.closeAllModals()
                            model.startConnect(target, null, "control", path)
                        }
                        else -> {
                            if (!m.url.startsWith("https://", ignoreCase = true)) {
                                m.err = "对方服务器地址要以 https:// 开头"
                            } else if (m.key.isBlank()) {
                                m.err = "请填写访问密钥"
                            } else {
                                val path = relayPath(p.server, "对方服务器", "连接 ${p.server}")
                                model.closeAllModals()
                                model.startConnect(target, null, "control", path)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun relayPath(server: String, label: String, first: String): PathInfo = PathInfo(
    name = server,
    label = label,
    src = "server",
    stages = listOf(first, "$server 协调打洞", "握手与端到端加密", ""),
    relayable = true,
    relayText = "打洞失败，已由 $server 中转",
)

@Composable
private fun AssistLineRow(model: DesktopModel, l: DesktopLine, selected: Boolean, onClick: () -> Unit) {
    val c = OreachTheme.colors
    DHoverBox(
        Modifier.fillMaxWidth().heightIn(min = 62.dp),
        shape = RoundedCornerShape(0.dp),
        selected = selected,
        selectedColor = c.primary.copy(alpha = 0.12f),
        onClick = onClick,
    ) {
        Row(
            Modifier.fillMaxSize().background(if (selected) c.primary.copy(alpha = 0.12f) else Color.Transparent).padding(horizontal = 24.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(c.srcOfficial), contentAlignment = Alignment.Center) {
                DIcon("srv", 14.dp, Color.White, 2.2f)
            }
            Column(Modifier.weight(1f)) {
                DTxt(l.name, color = if (selected) c.primary else c.onSurface, size = 16.sp, weight = FontWeight.Medium)
                DTxt(l.sub, modifier = Modifier.padding(top = 2.dp), color = if (selected) c.primary else c.onSurface2, size = 12.5.sp)
            }
            DLatency(model, l)
            if (selected) DIcon("check", 20.dp, c.primary, 2.2f)
        }
    }
}

@Composable
private fun NoticeBox(text: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 24.dp, top = 10.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(OreachTheme.colors.surface3)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        DTxt(text, color = OreachTheme.colors.onSurface2, size = 13.sp)
    }
}

@Composable
private fun PathFlow(nodes: List<Pair<String, String>>, highlight: Int) {
    val c = OreachTheme.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        nodes.forEachIndexed { i, (title, sub) ->
            if (i > 0) DIcon("chev-r", 14.dp, c.onSurface3, 2f)
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (i == highlight) c.srcServer.copy(alpha = 0.16f) else c.surface3)
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                DTxt(title, color = if (i == highlight) c.srcServer else c.onSurface, size = 13.sp, weight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                DTxt(sub, color = c.onSurface2, size = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
