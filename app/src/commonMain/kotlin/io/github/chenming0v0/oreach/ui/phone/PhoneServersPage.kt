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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.*
import kotlin.math.roundToInt

@Composable
fun PhoneServersPage(state: PhoneUiState) {
    PhonePageColumn {
        LargeTitle("服务器") {
            PillButton("添加", "plus", iconSize = 18.dp, iconStroke = 2f, onClick = { state.push(PhoneModal.AddServer()) })
        }
        val line = state.currentLine()
        Box(Modifier.guide(GuideTargetIds.SERVERS_DEFAULT).prototypeEnter(0)) {
            if (line == null) EmptyRouteHero(state) else RouteHero(state, line)
        }
        SmallTitle("登录")
        PhoneCard(Modifier.guide(GuideTargetIds.SERVERS_LOGIN).prototypeEnter(1)) {
            LoginRow(state, SourceKind.Official)
            LoginRow(state, SourceKind.Tailscale, divider = true)
        }
        SmallTitle("我的服务器${if (state.servers.isNotEmpty()) " ${state.servers.size}" else ""}")
        PhoneCard {
            state.servers.forEachIndexed { index, server ->
                ServerRow(state, server.id, divider = index > 0)
            }
            PhoneRow(
                title = "添加服务器",
                divider = state.servers.isNotEmpty(),
                modifier = Modifier.guide(GuideTargetIds.SERVERS_ADD),
                sub = "粘贴 TUI 输出的地址和证书指纹，或扫码",
                onClick = { state.push(PhoneModal.AddServer()) },
                iconContent = {
                    Box(Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(OreachTheme.colors.surface3), contentAlignment = Alignment.Center) {
                        PhoneIcon("plus", 18.dp, OreachTheme.colors.onSurface, 2f)
                    }
                },
            ) { ChevronRight() }
        }
        ErrorText(state.snapshot.account.notice?.message ?: state.actionError)
    }
}

@Composable
private fun EmptyRouteHero(state: PhoneUiState) {
    val signed = state.identities().isNotEmpty()
    Pressable(
        Modifier.fillMaxWidth().height(204.dp).clip(RoundedCornerShape(26.dp)),
        scale = 0.93f,
        onClick = { state.push(if (signed) PhoneModal.RoutePick() else PhoneModal.LoginPick()) },
    ) {
        Box(Modifier.fillMaxSize()) {
            ConstructivistBackground(SourceKind.None, Modifier.fillMaxSize())
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 17.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PText("默认线路", PhoneType.caption.copy(fontSize = 13.sp), Color.White.copy(alpha = 0.78f))
            }
            PrototypeRouteGlass(
                Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                    .fillMaxWidth().height(142.dp),
                empty = true,
            ) {
              Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                    PText("暂无可用线路", PhoneType.dialogTitle.copy(fontSize = 20.sp), Color.White)
                    Spacer(Modifier.height(6.dp))
                    PText(
                        defaultRouteEmptyReason(signed),
                        PhoneType.bodyTight.copy(lineHeight = 22.4.sp), Color.White.copy(alpha = 0.8f),
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    GlassPill(if (signed) "查看" else "去登录", chevron = true)
                }
              }
            }
        }
    }
}

@Composable
private fun RouteHero(state: PhoneUiState, line: PhoneLine) {
    val c = OreachTheme.colors
    val level = if (line.offline) "off" else state.level(state.latOf(line))
    val heroColor = when (level) {
        "good" -> Color(0xFF5EF29B)
        "fair" -> Color(0xFFFFC552)
        "poor" -> Color(0xFFFF7D73)
        else -> Color.White.copy(alpha = 0.5f)
    }
    Pressable(
        Modifier.fillMaxWidth().height(204.dp).clip(RoundedCornerShape(26.dp)),
        scale = 0.93f,
        onClick = { state.push(PhoneModal.RoutePick()) },
    ) {
        Box(Modifier.fillMaxSize()) {
            ConstructivistBackground(line.src, Modifier.fillMaxSize())
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 17.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PText("默认线路${if (state.isAuto()) " · 自动" else ""}", PhoneType.caption.copy(fontSize = 13.sp), Color.White.copy(alpha = 0.78f))
                Spacer(Modifier.width(8.dp))
                RouteStatusDot(active = line.base != null)
                Spacer(Modifier.width(5.dp))
                PText(if (line.base != null) "最近测速" else "待测速", PhoneType.micro, Color.White.copy(alpha = 0.6f))
            }
            PrototypeRouteGlass(
                Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                    .fillMaxWidth().height(142.dp),
            ) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(58.dp).padding(horizontal = 2.dp)) {
                    Sparkline(
                        state.routeHistory.values(state.snapshot, line.id),
                        Modifier.fillMaxSize().graphicsLayer { alpha = 0.38f },
                    )
                }
                Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PText(line.name, PhoneType.routeName, Color.White, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Box(
                        Modifier.height(24.dp).clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.16f))
                            .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        PText(line.src.label, PhoneType.micro.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium), Color.White, maxLines = 1)
                    }
                }
                Spacer(Modifier.height(3.dp))
                PText(state.lineMeta(line), PhoneType.caption, Color.White.copy(alpha = 0.72f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.weight(1f))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.padding(end = 2.dp, bottom = 9.dp)) { SignalBars(level, heroColor) }
                        PrototypeLatency(state.latOf(line)) {
                            PText(it, PhoneType.routeName.copy(fontSize = 32.sp, lineHeight = 32.sp, fontFeatureSettings = "tnum"), Color.White)
                        }
                        PText("ms", PhoneType.caption.copy(fontSize = 13.sp), Color.White.copy(alpha = 0.75f), Modifier.padding(bottom = 3.dp))
                        PText(
                            state.levelText(level),
                            PhoneType.caption.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium), heroColor, Modifier.padding(bottom = 3.dp),
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    GlassPill("切换线路", chevron = true)
                }
                }
            }
        }
    }
}

@Composable
private fun GlassPill(text: String, chevron: Boolean) {
    Row(
        Modifier.height(32.dp).clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = 0.18f))
            .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(16.dp))
            .padding(start = 14.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        PText(text, PhoneType.small.copy(fontWeight = FontWeight.Medium), Color.White, maxLines = 1)
        if (chevron) PhoneIcon("chev-r", 16.dp, Color.White, 2f)
    }
}

@Composable
private fun LoginRow(state: PhoneUiState, kind: SourceKind, divider: Boolean = false) {
    val c = OreachTheme.colors
    val on = if (kind == SourceKind.Official) state.officialLoggedIn else state.tsLoggedIn
    val title = if (kind == SourceKind.Official) "官方服务器" else "Tailscale"
    val status = if (kind == SourceKind.Official) state.snapshot.account.officialStatus
        else "正在重连".takeIf { state.snapshot.tailscale.reconnecting }
    val sub = when {
        status != null -> (if (kind == SourceKind.Official) state.officialAccount else state.tsName).ifBlank { title }
        kind == SourceKind.Official -> if (on) "${state.officialAccount} · 公益后端，永不收费" else "未登录 · 使用官方账号登录"
        on -> state.tsName
        else -> "未登录 · 登录后数秒接入 Tailnet"
    }
    PhoneRow(
        title = title,
        sub = sub,
        divider = divider,
        iconContent = { SourceSquare(kind, 30.dp, on) },
        onClick = {
            if (kind == SourceKind.Official) {
                state.push(if (on) PhoneModal.OfficialDetail() else PhoneModal.LoginOfficial())
            } else {
                state.push(if (on) PhoneModal.TsDetail() else PhoneModal.LoginTs())
            }
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (on || status != null) {
                PhoneTag(status ?: "已登录", sourceColor(kind, c))
                ChevronRight()
            } else {
                LoginBadge()
            }
        }
    }
}

@Composable
private fun ServerRow(state: PhoneUiState, id: String, divider: Boolean = false) {
    val c = OreachTheme.colors
    val server = state.servers.firstOrNull { it.id == id } ?: return
    val sample = state.snapshot.account.servers[server.id]?.latency
    val milliseconds = sample?.takeIf { it.reachable && !it.stale(state.snapshot.nowMillis) }?.milliseconds?.roundToInt()
    val stateText = when {
        !server.loggedIn -> "未登录"
        !server.online -> "离线"
        server.relay -> "中继可用"
        else -> "已登录"
    }
    PhoneRow(
        title = server.name,
        divider = divider,
        sub = "${state.hostOf(server.url)} · $stateText",
        iconContent = { SourceSquare(SourceKind.Server, 30.dp, server.loggedIn && server.online) },
        onClick = { state.push(PhoneModal.ServerDetail(server.id)) },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!server.loggedIn) {
                LoginBadge()
            } else Column(horizontalAlignment = Alignment.End) {
                if (milliseconds != null || !server.online) {
                    PhoneLatency(milliseconds, state.level(milliseconds), offline = !server.online, measuring = false)
                    if (milliseconds != null && server.online) PText("HTTPS", PhoneType.micro, c.onSurface2)
                } else PText(sample?.label(state.snapshot.nowMillis) ?: "待测速", PhoneType.caption, c.onSurface2)
            }
            ChevronRight()
        }
    }
}

@Composable
private fun LoginBadge() {
    val colors = OreachTheme.colors
    Box(Modifier.height(30.dp).clip(CircleShape).background(colors.primaryWeak).padding(horizontal = 13.dp), contentAlignment = Alignment.Center) {
        PText("登录", PhoneType.buttonSmall, colors.primary)
    }
}
