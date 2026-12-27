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

import androidx.compose.runtime.*
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.*

/* —— 默认线路 —— */
@Composable
internal fun ColumnScope.RouteContent(model: DesktopModel, m: RouteModal) {
    val c = OreachTheme.colors
    val snapshot = model.snapshot
    val lines = model.lines()
    val cur = model.currentLine()
    val auto = model.isAuto()
    val best = model.autoLine()
    DialogTitle("默认线路")
    DialogDesc("连接设备时默认走这条，连接前还能临时换", 4.dp)
    val profiles = snapshot.account.profiles
    val serverReadings = snapshot.serverProbeReadings()
    DDialogBody {
        RouteAutoRow(model, selected = auto, best = best, guideId = GuideTargetIds.ROUTE_AUTO)
        if (lines.isNotEmpty()) snapshot.connection.selectedDevice?.let { DialogDesc("设备候选 · ${it.name}", 0.dp) }
        RouteGroup("官方服务器", if (model.officialLoggedIn) model.officialAccount else "", GuideTargetIds.ROUTE_OFFICIAL) {
            if (model.officialLoggedIn) {
                val officialLines = lines.filter { it.src == "official" }
                if (officialLines.isEmpty()) DTxt("暂无官方线路", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), c.onSurface2, size = 12.5.sp)
                officialLines.forEach { l -> RouteLineRow(model, l, selected = !auto && cur?.id == l.id, inUse = auto && cur?.id == l.id) }
            } else {
                RouteLoginPrompt("未登录", "登录后选择设备，再查询真实线路", "去登录") { model.openModal(LoginOfficialModal()) }
            }
        }
        RouteGroup("我的服务器", if (model.servers.isEmpty()) "" else "${model.servers.size} 台", GuideTargetIds.ROUTE_SERVER) {
            if (model.servers.isEmpty()) {
                RouteLoginPrompt("还没有服务器", "粘贴 TUI 输出的两项凭证即可添加", "添加", icon = "plus") { model.openModal(AddServerModal()) }
            } else {
                val serverLines = lines.filter { it.src == "server" }
                serverLines.forEach { line -> RouteLineRow(model, line, selected = !auto && cur?.id == line.id, inUse = auto && cur?.id == line.id) }
                model.servers.filterNot { server -> serverLines.any { it.serverId == server.id } }.forEach { server ->
                    DialogRow(server.name, if (server.loggedIn) "暂无可用线路" else "未登录", flexibleKey = true)
                }
            }
        }
        RouteGroup("Tailscale", if (model.tsLoggedIn) model.tsName else "", GuideTargetIds.ROUTE_TS) {
            if (model.tsLoggedIn) {
                val tailnetLines = lines.filter { it.src == "ts" }
                if (tailnetLines.isEmpty()) DTxt("暂无 Tailscale 线路", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), c.onSurface2, size = 12.5.sp)
                tailnetLines.forEach { l -> RouteLineRow(model, l, selected = !auto && cur?.id == l.id, inUse = auto && cur?.id == l.id) }
            } else {
                RouteLoginPrompt("未登录", "登录后可选点对点直连或 DERP 中转", "去登录") { model.openModal(LoginTsModal()) }
            }
        }
        if (lines.isEmpty()) DialogDesc(defaultRouteEmptyReason(model.identities().isNotEmpty()), 0.dp)
        RouteGroup("服务器 HTTPS 测速", "") {
            if (serverReadings.isEmpty()) DialogDesc("重新测速只测到服务器的耗时", 0.dp)
            else serverReadings.forEach { (name, reading) -> DialogRow(name, reading, flexibleKey = true) }
        }
        ErrText(m.error)
    }
    BtnRow {
        DSecondaryButton(if (m.measuring) "测速中…" else "重新测速", Modifier.weight(1f), enabled = !m.measuring && profiles.isNotEmpty()) {
            m.measuring = true
            m.error = null
            model.perform(UiAction.MeasureServers) { result ->
                m.measuring = false
                m.error = (result as? UiResult.Unavailable)?.reason
            }
        }
        DPrimaryButton("完成", Modifier.weight(1f)) { model.closeModal() }
    }
}

@Composable
internal fun RouteGroup(title: String, right: String, guideId: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val c = OreachTheme.colors
    Column(Modifier.fillMaxWidth().then(if (guideId != null) Modifier.guide(guideId) else Modifier)) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            DTxt(title, modifier = Modifier.weight(1f), color = c.onSurface2, size = 12.5.sp, weight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.width(10.dp))
            DTxt(right, modifier = Modifier.weight(1f), align = TextAlign.End, color = c.onSurface2, size = 12.5.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        content()
    }
}

@Composable
internal fun RouteAutoRow(model: DesktopModel, selected: Boolean, best: DesktopLine?, guideId: String? = null) {
    val c = OreachTheme.colors
    DHoverBox(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 62.dp)
            .then(if (guideId != null) Modifier.guide(guideId) else Modifier),
        shape = RoundedCornerShape(0.dp),
        selected = selected,
        selectedColor = c.primaryWeak,
        onClick = { model.perform(UiAction.SelectRoute(null)) },
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = 62.dp).padding(horizontal = 24.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(c.primary), contentAlignment = Alignment.Center) { DIcon("bolt", 14.dp, Color.White, 2.2f) }
            Column(Modifier.weight(1f)) {
                DTxt("自动选择", color = if (selected) c.primary else c.onSurface, size = 16.sp, weight = FontWeight.Medium)
                DTxt(if (best != null) "当前自动候选：${best.name}" else "查询设备后按真实候选选择", modifier = Modifier.padding(top = 2.dp), color = if (selected) c.primary else c.onSurface2, size = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box(Modifier.size(20.dp)) { if (selected) DIcon("check", 20.dp, c.primary, 2.2f) }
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
        selectedColor = c.primaryWeak,
        enabled = l.ok,
        onClick = if (l.ok) {
            {
                model.perform(UiAction.SelectRoute(l.id))
            }
        } else null,
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = 62.dp).padding(horizontal = 24.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(if (l.ok) srcColor else c.off), contentAlignment = Alignment.Center) {
                DIcon("srv", 14.dp, Color.White, 2.2f)
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DTxt(l.name, modifier = Modifier.weight(1f, fill = false), color = if (l.ok) (if (selected) c.primary else c.onSurface) else c.onSurface3,
                        size = 16.sp, weight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            DRouteReading(model, l)
            Box(Modifier.size(20.dp)) { if (selected) DIcon("check", 20.dp, c.primary, 2.2f) }
        }
    }
}

@Composable
internal fun RouteLoginPrompt(title: String, sub: String, link: String, icon: String = "srv", onClick: () -> Unit) {
    val c = OreachTheme.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 62.dp).clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(c.off), contentAlignment = Alignment.Center) {
            DIcon(icon, 14.dp, Color.White, 2.2f)
        }
        Column(Modifier.weight(1f)) {
            DTxt(title, size = 16.sp, weight = FontWeight.Medium)
            DTxt(sub, modifier = Modifier.padding(top = 2.dp), color = c.onSurface2, size = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DTxt(link, color = c.primary, size = 14.sp, weight = FontWeight.Medium)
    }
}
