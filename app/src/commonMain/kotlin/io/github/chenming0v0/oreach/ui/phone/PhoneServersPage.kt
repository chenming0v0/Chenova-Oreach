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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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

@Composable
fun PhoneServersPage(state: PhoneUiState) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 28.dp),
    ) {
        LargeTitle("服务器") {
            PillButton("添加", "plus", onClick = { state.push(PhoneModal.AddServer()) })
        }
        val line = state.currentLine()
        Box(Modifier.guide(GuideTargetIds.SERVERS_DEFAULT).prototypeEnter(0)) {
            if (line == null) EmptyRouteHero(state) else RouteHero(state, line)
        }
        SmallTitle("登录")
        PhoneCard(Modifier.guide(GuideTargetIds.SERVERS_LOGIN).prototypeEnter(1)) {
            LoginRow(state, SourceKind.Official)
            RowDivider()
            LoginRow(state, SourceKind.Tailscale)
        }
        SmallTitle("我的服务器${if (state.servers.isNotEmpty()) " ${state.servers.size}" else ""}")
        PhoneCard {
            state.servers.forEachIndexed { index, server ->
                if (index > 0) RowDivider()
                ServerRow(state, server.id)
            }
            if (state.servers.isNotEmpty()) RowDivider()
            PhoneRow(
                title = "添加服务器",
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
        scale = 0.985f,
        onClick = { state.push(if (signed) PhoneModal.RoutePick() else PhoneModal.LoginPick()) },
    ) {
        Box(Modifier.fillMaxSize()) {
            ConstructivistBackground(SourceKind.None, Modifier.fillMaxSize())
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 17.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PText("默认线路", PhoneType.caption, Color.White.copy(alpha = 0.78f))
            }
            Column(
                Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                    .fillMaxWidth().height(142.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Brush.linearGradient(listOf(Color.White.copy(alpha = 0.20f), Color.White.copy(alpha = 0.06f), Color.White.copy(alpha = 0.10f))))
                    .border(1.dp, Color.White.copy(alpha = 0.24f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                    PText("暂无可用线路", PhoneType.dialogTitle.copy(fontSize = 20.sp), Color.White)
                    Spacer(Modifier.height(6.dp))
                    PText(
                        if (signed) "先在设备页选择目标，再查询真实候选线路" else "登录官方账号、自建服务器或 Tailscale 后选择目标",
                        PhoneType.small, Color.White.copy(alpha = 0.8f),
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    GlassPill(if (signed) "查看" else "去登录", chevron = true)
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
        scale = 0.985f,
        onClick = { state.push(PhoneModal.RoutePick()) },
    ) {
        Box(Modifier.fillMaxSize()) {
            ConstructivistBackground(line.src, Modifier.fillMaxSize())
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 17.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PText("默认线路${if (state.isAuto()) " · 自动" else ""}", PhoneType.caption, Color.White.copy(alpha = 0.78f))
                Spacer(Modifier.weight(1f))
                Box(Modifier.size(12.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(12.dp).clip(CircleShape).background(Color(0xFF5EF29B).copy(alpha = 0.2f)))
                    Box(Modifier.size(6.dp).clip(CircleShape).background(Color(0xFF5EF29B)))
                }
                Spacer(Modifier.width(5.dp))
                PText(if (line.ok) "候选有效" else "需刷新", PhoneType.micro, Color.White.copy(alpha = 0.6f))
            }
            Box(
                Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                    .fillMaxWidth().height(142.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Brush.linearGradient(listOf(Color.White.copy(alpha = 0.20f), Color.White.copy(alpha = 0.06f), Color.White.copy(alpha = 0.10f))))
                    .border(1.dp, Color.White.copy(alpha = 0.24f), RoundedCornerShape(20.dp)),
            ) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(58.dp).padding(horizontal = 2.dp)) {
                    Sparkline(
                        state.histories[line.id] ?: emptyList(),
                        Modifier.fillMaxSize().graphicsLayer { alpha = 0.38f },
                    )
                }
                Column(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PText(line.name, PhoneType.routeName, Color.White, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Box(
                        Modifier.height(24.dp).clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.16f))
                            .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        PText(line.src.label, PhoneType.micro.copy(fontWeight = FontWeight.Medium), Color.White, maxLines = 1)
                    }
                }
                Spacer(Modifier.height(3.dp))
                PText(state.lineMeta(line), PhoneType.caption, Color.White.copy(alpha = 0.72f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.weight(1f))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.padding(bottom = 5.dp)) { SignalBars(level, heroColor) }
                        PText(
                            if (state.measuring) "--" else "${state.latOf(line) ?: "--"}",
                            PhoneType.routeName.copy(fontSize = 32.sp, lineHeight = 32.sp),
                            Color.White,
                        )
                        PText("ms", PhoneType.caption, Color.White.copy(alpha = 0.75f), Modifier.padding(bottom = 3.dp))
                        PText(
                            if (state.measuring) "测速中" else state.levelText(level),
                            PhoneType.caption.copy(fontWeight = FontWeight.Medium), heroColor, Modifier.padding(bottom = 3.dp),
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
    ) {
        PText(text, PhoneType.small.copy(fontWeight = FontWeight.Medium), Color.White, maxLines = 1)
        if (chevron) PhoneIcon("chev-r", 16.dp, Color.White, 2f)
    }
}

@Composable
private fun LoginRow(state: PhoneUiState, kind: SourceKind) {
    val c = OreachTheme.colors
    val on = if (kind == SourceKind.Official) state.officialLoggedIn else state.tsLoggedIn
    val title = if (kind == SourceKind.Official) "官方服务器" else "Tailscale"
    val sub = if (kind == SourceKind.Official) {
        if (on) "${state.officialAccount} · 公益后端，永不收费" else "未登录 · 使用官方账号登录"
    } else {
        if (on) "${state.tsName} · ${state.tsTailnet}" else "未登录 · 授权后接入 Tailnet"
    }
    PhoneRow(
        title = title,
        sub = sub,
        iconContent = { SourceSquare(kind, 30.dp, on) },
        onClick = {
            if (kind == SourceKind.Official) {
                state.push(if (on) PhoneModal.OfficialDetail() else PhoneModal.LoginOfficial())
            } else {
                state.push(if (on) PhoneModal.TsDetail() else PhoneModal.LoginTs())
            }
        },
    ) {
        if (on) {
            PhoneTag("已登录", sourceColor(kind, c))
            ChevronRight()
        } else {
            Box(Modifier.padding(end = 2.dp)) {
                PhoneMiniButton("登录") {
                    state.push(if (kind == SourceKind.Official) PhoneModal.LoginOfficial() else PhoneModal.LoginTs())
                }
            }
        }
    }
}

@Composable
private fun ServerRow(state: PhoneUiState, id: String) {
    val c = OreachTheme.colors
    val server = state.servers.firstOrNull { it.id == id } ?: return
    val latency = state.snapshot.phoneServerLatency(server.id)
    val stateText = when {
        !server.loggedIn -> "未登录"
        !server.online -> "离线"
        server.relay -> "中继可用"
        else -> "已登录"
    }
    PhoneRow(
        title = server.name,
        sub = "${state.hostOf(server.url)} · $stateText · $latency",
        iconContent = { SourceSquare(SourceKind.Server, 30.dp, server.loggedIn && server.online) },
        onClick = { state.push(PhoneModal.ServerDetail(server.id)) },
    ) {
        if (!server.loggedIn) {
            Box(Modifier.padding(end = 2.dp)) {
                PhoneMiniButton("登录") { state.push(PhoneModal.LoginServer(server.id)) }
            }
        }
        ChevronRight()
    }
}
