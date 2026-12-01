// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.Canvas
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
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

private fun heroBase(src: String): List<Color> = when (src) {
    "server" -> listOf(Color(0xFF052520), Color(0xFF0B4A3C), Color(0xFF1A6FD6))
    "ts" -> listOf(Color(0xFF140C36), Color(0xFF3A2B8C), Color(0xFF4A5BF0))
    "none" -> listOf(Color(0xFF15171D), Color(0xFF23262E), Color(0xFF2D3343))
    else -> listOf(Color(0xFF0B1236), Color(0xFF2A2B6B), Color(0xFF5A37D8))
}

@Composable
fun ServersPage(model: DesktopModel) {
    val c = OreachTheme.colors
    DPageColumn {
        DPageTitle("服务器") {
            Row(
                Modifier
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
        DSmallTitle("登录")
        Column(Modifier.fillMaxWidth().guide(GuideTargetIds.SERVERS_LOGIN).clip(RoundedCornerShape(18.dp)).background(c.surface)) {
            LoginRow(model, "official")
            Box(Modifier.fillMaxWidth().height(1.dp).padding(start = 62.dp).background(c.divider))
            LoginRow(model, "ts")
        }
        DSmallTitle("我的服务器" + if (model.servers.isNotEmpty()) " ${model.servers.size}" else "")
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.surface)) {
            model.servers.forEachIndexed { index, s ->
                if (index > 0) Box(Modifier.fillMaxWidth().height(1.dp).padding(start = 62.dp).background(c.divider))
                ServerRow(model, s)
            }
            if (model.servers.isNotEmpty()) Box(Modifier.fillMaxWidth().height(1.dp).padding(start = 62.dp).background(c.divider))
            AddServerRow(model)
        }
    }
}

@Composable
private fun RouteHero(model: DesktopModel) {
    val c = OreachTheme.colors
    val line = model.currentLine()
    val src = line?.src ?: "none"
    val colors = heroBase(src)
    Box(
        Modifier
            .fillMaxWidth()
            .height(220.dp)
            .clip(RoundedCornerShape(26.dp))
            .guide(GuideTargetIds.SERVERS_DEFAULT)
            .clickable { model.openModal(if (model.identities().isEmpty()) LoginPickModal() else RouteModal()) },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Brush.linearGradient(listOf(colors[0], colors[1], colors[2]), start = Offset.Zero, end = Offset(size.width, size.height)))
            drawCircle(colors[2].copy(alpha = 0.35f), size.minDimension * 0.55f, Offset(size.width * 0.82f, size.height * 0.24f))
            drawCircle(colors[1].copy(alpha = 0.5f), size.minDimension * 0.42f, Offset(size.width * 0.18f, size.height * 0.88f))
            val p = Path().apply {
                moveTo(0f, size.height * 0.58f)
                cubicTo(size.width * 0.3f, size.height * 0.36f, size.width * 0.6f, size.height * 0.4f, size.width, size.height * 0.3f)
                lineTo(size.width, size.height)
                lineTo(0f, size.height)
                close()
            }
            drawPath(p, Brush.verticalGradient(listOf(colors[2].copy(alpha = 0.18f), Color.Transparent)))
        }
        Row(
            Modifier.align(Alignment.TopStart).fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 17.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DTxt("默认线路" + if (line != null && model.isAuto()) " · 自动" else "", color = Color(0xC7FFFFFF), size = 13.sp)
            Spacer(Modifier.weight(1f))
            if (line != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(Modifier.size(6.dp).clip(RoundedCornerShape(3.dp)).background(Color(0xFF5EF29B)))
                    DTxt("实时", color = Color(0x99FFFFFF), size = 11.5.sp)
                }
            }
        }
        DGlassCard(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp).height(158.dp)) {
            if (line == null) {
                Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp)) {
                    DTxt("暂无可用线路", color = Color.White, size = 20.sp, weight = FontWeight.SemiBold)
                    DTxt(
                        "登录官方账号、添加自己的服务器或登录 Tailscale 后即可选择",
                        modifier = Modifier.padding(top = 6.dp),
                        color = Color(0xCCFFFFFF), size = 14.sp,
                    )
                    Spacer(Modifier.weight(1f))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        HeroSwitch(if (model.identities().isEmpty()) "去登录" else "查看")
                    }
                }
            } else {
                DSparkline(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(58.dp), seed = line.base ?: 0)
                Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        DTxt(line.name, modifier = Modifier.weight(1f), color = Color.White, size = 23.sp, weight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0x29FFFFFF))
                                .border(1.dp, Color(0x38FFFFFF), RoundedCornerShape(12.dp))
                                .padding(horizontal = 10.dp, vertical = 3.dp),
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
        DTxt("${ms ?: "--"}", color = Color.White, size = 32.sp, weight = FontWeight.SemiBold, maxLines = 1)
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
private fun LoginRow(model: DesktopModel, kind: String) {
    val c = OreachTheme.colors
    val official = kind == "official"
    val on = if (official) model.officialLoggedIn else model.tsLoggedIn
    val srcColor = if (official) c.srcOfficial else c.srcTs
    val title = if (official) "官方服务器" else "Tailscale"
    val sub = when {
        official && on -> "${model.officialAccount} · 公益后端，永不收费"
        official -> "未登录 · 使用官方账号登录"
        on -> "${model.tsName} · ${model.tsTailnet}"
        else -> "未登录 · 登录后数秒接入 Tailnet"
    }
    DSurfaceRow(
        Modifier.fillMaxWidth().heightIn(min = 66.dp),
        base = Color.Transparent,
        onClick = { model.openModal(if (on) (if (official) OfficialDetailModal() else TsDetailModal()) else (if (official) LoginOfficialModal() else LoginTsModal())) },
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 16.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(if (on) srcColor else c.off),
                contentAlignment = Alignment.Center,
            ) { DIcon("srv", 16.dp, Color.White, 2f) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                DTxt(title, size = 16.sp, weight = FontWeight.Medium, maxLines = 1)
                DTxt(sub, modifier = Modifier.padding(top = 3.dp), color = c.onSurface2, size = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (on) {
                DTag("已登录", srcColor)
                Spacer(Modifier.width(6.dp))
                DIcon("chev-r", 18.dp, c.onSurface3, 1.8f)
            } else {
                Box(
                    Modifier.clip(RoundedCornerShape(15.dp)).background(c.primary.copy(alpha = 0.15f)).padding(horizontal = 13.dp, vertical = 6.dp),
                ) { DTxt("登录", color = c.primary, size = 13.5.sp, weight = FontWeight.Medium) }
            }
        }
    }
}

@Composable
private fun ServerRow(model: DesktopModel, s: DesktopServer) {
    val c = OreachTheme.colors
    val line = model.line("srv-" + s.id)
    val state = when {
        !s.loggedIn -> "未登录"
        !s.online -> "离线"
        s.relay -> "中继可用"
        else -> "仅打洞"
    }
    DSurfaceRow(
        Modifier.fillMaxWidth().heightIn(min = 66.dp),
        base = Color.Transparent,
        onClick = { model.openModal(ServerDetailModal(s.id)) },
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 16.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(if (s.loggedIn && s.online) c.srcServer else c.off),
                contentAlignment = Alignment.Center,
            ) { DIcon("srv", 16.dp, Color.White, 2f) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                DTxt(s.name, size = 16.sp, weight = FontWeight.Medium, maxLines = 1)
                DTxt("${model.hostOf(s.url)} · $state", modifier = Modifier.padding(top = 3.dp), color = c.onSurface2, size = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (s.loggedIn && line != null) {
                DLatency(model, line)
            } else {
                Box(
                    Modifier.clip(RoundedCornerShape(15.dp)).background(c.primary.copy(alpha = 0.15f)).padding(horizontal = 13.dp, vertical = 6.dp),
                ) { DTxt("登录", color = c.primary, size = 13.5.sp, weight = FontWeight.Medium) }
            }
            Spacer(Modifier.width(8.dp))
            DIcon("chev-r", 18.dp, c.onSurface3, 1.8f)
        }
    }
}

@Composable
private fun AddServerRow(model: DesktopModel) {
    val c = OreachTheme.colors
    DSurfaceRow(
        Modifier.fillMaxWidth().heightIn(min = 66.dp),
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
                DTxt("添加服务器", size = 16.sp, weight = FontWeight.Medium, maxLines = 1)
                DTxt("粘贴 TUI 输出的地址和证书指纹，或扫码", modifier = Modifier.padding(top = 3.dp), color = c.onSurface2, size = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            DIcon("chev-r", 18.dp, c.onSurface3, 1.8f)
        }
    }
}
