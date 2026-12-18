// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.phone.Sparkline
import kotlin.math.roundToInt

@Composable
fun ServersPage(model: DesktopModel) {
    val c = OreachTheme.colors
    DPageColumn {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 22.dp, bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            ServerListText("服务器", size = 30.sp, lineHeight = 41.sp, modifier = Modifier.semantics { heading() }, weight = FontWeight.Bold, letterSpacing = 0.5.sp)
            Row(
                Modifier
                    .guide(GuideTargetIds.SERVERS_ADD)
                    .height(40.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(c.surface)
                    .clickable { model.openModal(AddServerModal()) }
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DIcon("plus", 18.dp, c.onSurface, 2f)
                DTxt("添加", size = 15.sp, weight = FontWeight.Medium)
            }
        }
        RouteHero(model)
        ServerSectionTitle("登录")
        Column(Modifier.fillMaxWidth().prototypeEnter(1).guide(GuideTargetIds.SERVERS_LOGIN).clip(RoundedCornerShape(18.dp)).background(c.surface)) {
            LoginRow(model, "official")
            LoginRow(model, "ts", divider = true)
        }
        ServerSectionTitle("我的服务器" + if (model.servers.isNotEmpty()) " ${model.servers.size}" else "")
        Column(Modifier.fillMaxWidth().prototypeEnter(2).clip(RoundedCornerShape(18.dp)).background(c.surface)) {
            model.servers.forEachIndexed { index, s ->
                ServerRow(model, s, divider = index > 0)
            }
            AddServerRow(model, divider = model.servers.isNotEmpty())
        }
    }
}

@Composable
private fun RouteHero(model: DesktopModel) {
    val c = OreachTheme.colors
    val line = model.currentLine()
    val src = line?.src ?: "none"
    Box(
        Modifier
            .fillMaxWidth()
            .prototypeEnter(0)
            .height(220.dp)
            .clip(RoundedCornerShape(26.dp))
            .guide(GuideTargetIds.SERVERS_DEFAULT)
            .clickable { model.openModal(if (model.identities().isEmpty()) LoginPickModal() else RouteModal()) },
    ) {
        PrototypeRouteBackground(src, Modifier.fillMaxSize())
        Row(
            Modifier.align(Alignment.TopStart).fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 17.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DTxt("默认线路" + if (line != null && model.isAuto()) " · 自动" else "", color = Color(0xC7FFFFFF), size = 13.sp)
            if (line != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    RouteStatusDot(active = line.base != null)
                    DTxt(if (line.base != null) "最近测速" else "待测速", color = Color(0x99FFFFFF), size = 11.5.sp)
                }
            }
        }
        PrototypeRouteGlass(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp).height(158.dp),
            empty = line == null,
        ) {
            if (line == null) {
                Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Column(Modifier.weight(1f).padding(top = 15.dp)) {
                        DTxt("暂无可用线路", color = Color.White, size = 20.sp, weight = FontWeight.SemiBold)
                        DTxt(
                            defaultRouteEmptyReason(model.identities().isNotEmpty()),
                            modifier = Modifier.padding(top = 6.dp),
                            color = Color(0xCCFFFFFF), size = 14.sp,
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        HeroSwitch(if (model.identities().isEmpty()) "去登录" else "查看")
                    }
                }
            } else {
                Sparkline(model.routeHistory.values(model.snapshot, line.id), Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(58.dp).padding(horizontal = 2.dp))
                Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        DTxt(line.name, modifier = Modifier.weight(1f), color = Color.White, size = 23.sp, weight = FontWeight(650),
                            letterSpacing = 0.3.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Box(
                            Modifier
                                .height(24.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0x29FFFFFF))
                                .border(1.dp, Color(0x38FFFFFF), RoundedCornerShape(12.dp))
                                .padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) { DTxt(if (line.src == "official") "官方服务器" else if (line.src == "server") "自有服务器" else "Tailscale", color = Color.White, size = 12.sp, weight = FontWeight.Medium) }
                    }
                    DTxt(model.lineMeta(line), modifier = Modifier.padding(top = 3.dp), color = Color(0xB8FFFFFF), size = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.weight(1f))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                        HeroLatency(model, line)
                        Spacer(Modifier.weight(1f))
                        HeroSwitch("切换线路")
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroLatency(model: DesktopModel, line: DesktopLine) {
    val ms = model.latOf(line)
    val level = model.level(ms)
    val color = when (level) {
        "good" -> Color(0xFF5EF29B); "fair" -> Color(0xFFFFC552); "poor" -> Color(0xFFFF7D73); else -> Color(0x80FFFFFF)
    }
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.padding(bottom = 6.dp)) { DBars(level, color) }
        PrototypeLatency(ms) { DTxt(it, color = Color.White, size = 32.sp, weight = FontWeight(650), lineHeight = 32.sp, maxLines = 1) }
        DTxt("ms", modifier = Modifier.padding(bottom = 5.dp), color = Color(0xBFFFFFFF), size = 13.sp)
        DTxt(model.levelText(level), modifier = Modifier.padding(start = 2.dp, bottom = 5.dp), color = color, size = 13.sp, weight = FontWeight.Medium)
    }
}

@Composable
private fun HeroSwitch(label: String) {
    Row(
        Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0x2EFFFFFF))
            .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(16.dp))
            .padding(start = 14.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        DTxt(label, color = Color.White, size = 13.5.sp, weight = FontWeight.Medium)
        DIcon("chev-r", 16.dp, Color.White, 2f)
    }
}

@Composable
private fun LoginRow(model: DesktopModel, kind: String, divider: Boolean = false) {
    val c = OreachTheme.colors
    val official = kind == "official"
    val on = if (official) model.officialLoggedIn else model.tsLoggedIn
    val srcColor = if (official) c.srcOfficial else c.srcTs
    val title = if (official) "官方服务器" else "Tailscale"
    val status = if (official) model.snapshot.account.officialStatus else "正在重连".takeIf { model.snapshot.tailscale.reconnecting }
    val sub = when {
        status != null -> (if (official) model.officialAccount else model.tsName).ifBlank { title }
        official && on -> "${model.officialAccount} · 公益后端，永不收费"
        official -> "未登录 · 使用官方账号登录"
        on -> model.tsName
        else -> "未登录 · 登录后数秒接入 Tailnet"
    }
    DSurfaceRow(
        Modifier.fillMaxWidth().heightIn(min = 66.dp).serverRowDivider(divider, c.divider),
        base = Color.Transparent,
        onClick = { model.openModal(if (on) (if (official) OfficialDetailModal() else TsDetailModal()) else (if (official) LoginOfficialModal() else LoginTsModal())) },
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 16.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(if (on) srcColor else c.off),
                contentAlignment = Alignment.Center,
            ) { DIcon("srv", 18.dp, Color.White, 2f) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                ServerListText(title, size = 16.sp, lineHeight = if (official) 22.sp else 20.sp, weight = FontWeight.Medium)
                ServerListText(sub, size = 13.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 3.dp), color = c.onSurface2)
            }
            Spacer(Modifier.width(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (on || status != null) {
                    DTag(status ?: "已登录", srcColor)
                    DIcon("chev-r", 18.dp, c.onSurface3, 1.8f)
                } else {
                    ServerLoginLabel()
                }
            }
        }
    }
}

@Composable
private fun ServerRow(model: DesktopModel, s: DesktopServer, divider: Boolean) {
    val c = OreachTheme.colors
    val now = model.snapshot.nowMillis
    val sample = model.snapshot.account.servers[s.id]?.latency
    val freshSample = sample?.takeUnless { it.stale(now) }
    val milliseconds = freshSample?.takeIf { it.reachable }?.milliseconds?.roundToInt()
    val state = when {
        !s.loggedIn -> "未登录"
        !s.online -> "离线"
        s.relay -> "中继可用"
        else -> "已登录"
    }
    DSurfaceRow(
        Modifier.fillMaxWidth().heightIn(min = 66.dp).serverRowDivider(divider, c.divider),
        base = Color.Transparent,
        onClick = { model.openModal(ServerDetailModal(s.id)) },
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 16.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(if (s.loggedIn && s.online) c.srcServer else c.off),
                contentAlignment = Alignment.Center,
            ) { DIcon("srv", 18.dp, Color.White, 2f) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                ServerListText(s.name, size = 16.sp, lineHeight = 22.sp, weight = FontWeight.Medium)
                ServerListText("${model.hostOf(s.url)} · $state", size = 13.sp, lineHeight = 17.sp,
                    modifier = Modifier.padding(top = 3.dp), color = c.onSurface2)
            }
            Spacer(Modifier.width(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (s.loggedIn) {
                    if (milliseconds != null) {
                        val level = model.level(milliseconds)
                        val color = when (level) { "good" -> c.good; "fair" -> c.fair; "poor" -> c.poor; else -> c.off }
                        DBars(level, color)
                        DTxt("$milliseconds ms", color = color, size = 13.sp)
                        DTxt("HTTPS", color = c.onSurface2, size = 10.sp)
                    } else {
                        if (freshSample?.reachable == false) DBars("off", c.off)
                        DTxt(sample?.label(now) ?: "待测速", color = c.onSurface2, size = 12.sp)
                    }
                } else {
                    ServerLoginLabel()
                }
                DIcon("chev-r", 18.dp, c.onSurface3, 1.8f)
            }
        }
    }
}

@Composable
private fun AddServerRow(model: DesktopModel, divider: Boolean) {
    val c = OreachTheme.colors
    DSurfaceRow(
        Modifier.fillMaxWidth().heightIn(min = 66.dp).serverRowDivider(divider, c.divider),
        base = Color.Transparent,
        onClick = { model.openModal(AddServerModal()) },
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 16.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(c.surface3),
                contentAlignment = Alignment.Center,
            ) { DIcon("plus", 18.dp, c.onSurface, 2f) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                ServerListText("添加服务器", size = 16.sp, lineHeight = 22.sp, weight = FontWeight.Medium)
                ServerListText("粘贴 TUI 输出的地址和证书指纹", size = 13.sp, lineHeight = 17.sp,
                    modifier = Modifier.padding(top = 3.dp), color = c.onSurface2)
            }
            Spacer(Modifier.width(14.dp))
            DIcon("chev-r", 18.dp, c.onSurface3, 1.8f)
        }
    }
}

// 分隔线覆盖下一行顶部，不参与测量，也不被行的按压背景遮住。
private fun Modifier.serverRowDivider(visible: Boolean, color: Color): Modifier = drawWithContent {
    drawContent()
    if (visible) drawRect(color, Offset(62.dp.toPx(), 0f), Size(size.width - 62.dp.toPx(), 1.dp.toPx()))
}

@Composable
private fun ServerSectionTitle(text: String) {
    ServerListText(text, size = 13.5.sp, lineHeight = 18.sp, weight = FontWeight.Medium,
        color = OreachTheme.colors.onSurface2,
        modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 20.dp, bottom = 9.dp))
}

@Composable
private fun ServerLoginLabel() {
    val c = OreachTheme.colors
    Box(
        Modifier.height(30.dp).clip(RoundedCornerShape(15.dp))
            .background(c.primaryWeak).padding(horizontal = 13.dp),
        contentAlignment = Alignment.Center,
    ) { ServerListText("登录", size = 13.5.sp, lineHeight = 18.sp, color = c.primary, weight = FontWeight.Medium) }
}

// 原型 normal 行框按云端原图取值；保留首尾留白，避免字体默认行高继续累计。
@Composable
private fun ServerListText(
    text: String,
    size: TextUnit,
    lineHeight: TextUnit,
    modifier: Modifier = Modifier,
    color: Color = OreachTheme.colors.onSurface,
    weight: FontWeight = FontWeight.Normal,
    letterSpacing: TextUnit = TextUnit.Unspecified,
) {
    BasicText(
        text, modifier,
        style = TextStyle(color = color, fontSize = size, fontWeight = weight, fontFamily = OreachTheme.type.fontFamily,
            letterSpacing = letterSpacing, lineHeight = lineHeight, lineHeightStyle = LineHeightStyle(
                LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None, LineHeightStyle.Mode.Fixed)),
        maxLines = 1, overflow = TextOverflow.Ellipsis, softWrap = false,
    )
}
