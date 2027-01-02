// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.border

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.theme.PrototypeEnter
import io.github.chenming0v0.oreach.ui.theme.prototypeEnter
import io.github.chenming0v0.oreach.ui.integration.*

internal fun UiSnapshot.desktopCanConnect(device: io.github.chenming0v0.oreach.domain.SavedDevice, routeId: String?): Boolean =
    !isLocalDevice(device) && !media.retainsResources && connection.selectedDevice?.sameRecord(device) == true &&
        connection.canConnectRoute(device, routeId, nowMillis)

private fun modeLabel(mode: String): String = when (mode) {
    "files" -> "文件传输"
    "view" -> "观看模式"
    "term" -> "终端"
    else -> "远程控制"
}

private fun modeLast(mode: String): String = when (mode) {
    "files" -> "打开文件传输"
    "view" -> "进入观看模式"
    "term" -> "打开终端"
    else -> "进入远控画面"
}

@Composable
fun ColumnScope.ConnectRouteContent(model: DesktopModel, m: ConnectRouteModal) {
    val c = OreachTheme.colors
    val d = model.visibleDevices().singleOrNull { it.id == m.deviceId }
    val state = model.snapshot.connection
    val target = model.savedDevice(m.deviceId)
    DialogTitle("${modeLabel(m.mode)} · 选择线路")
    if (d == null || target == null || !d.matchesTarget(target) || d.local || model.snapshot.isLocalDevice(target) ||
        (m.target != null && !m.target.sameRecord(target))) {
        DialogDesc("目标已变化或为本机，请重新选择其他设备。")
        BtnRow { DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() } }
        return
    }
    LaunchedEffect(m) { if (!m.guidePreview && !m.requested) model.discover(m) }
    val matching = state.selectedDevice?.sameRecord(target) == true && state.routeTarget == d.did
    val lines = if (matching) model.lines().filter { it.src != "direct" && it.targetDeviceId == d.did &&
        (if (it.src == "ts") d.profileId == io.github.chenming0v0.oreach.domain.TAILSCALE_IDENTITY else it.serverId == d.profileId) } else emptyList()
    val busy = m.busy || state.routesBusy
    val availableIds = lines.filter { it.ok }.map { it.id }
    val fastestId = model.snapshot.fastestCandidate(availableIds)
    LaunchedEffect(m, busy, availableIds) {
        if (!busy && !m.selectionInitialized && m.pick == null) {
            m.pick = model.defaultPick(d) ?: availableIds.firstOrNull()
            m.selectionInitialized = m.pick != null
        }
    }
    val selected = lines.firstOrNull { it.id == m.pick && it.ok }
    val routesExpired = lines.any { it.latencyLabel == "已过期" }
    DialogDesc("${d.name} · 只显示当前来源的可用线路", 4.dp)
    if (d.assistanceUnknown) DialogDesc(TAILNET_PEER_READINESS, 4.dp)
    DDialogBody {
        if (busy) Row(Modifier.fillMaxWidth().guide(GuideTargetIds.PICK_LOADING).padding(24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DSpinner(22.dp, c.primary); DTxt("正在查询可用线路…", size = 14.sp)
        }
        if (lines.isNotEmpty()) {
            val guide = if (!busy && availableIds.isNotEmpty()) Modifier.guide(GuideTargetIds.PICK_GROUP) else Modifier
            Column(Modifier.fillMaxWidth().then(guide)) {
                val source = model.snapshot.sourceKey(target.profileId)
                Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f, fill = false)) { DeviceSourceTag(model, source) }
                    DTxt(model.accountName(source), modifier = Modifier.weight(1f), color = c.onSurface2,
                        size = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                lines.forEachIndexed { index, line ->
                    key(line.id) {
                        val checked = line.ok && line.id == m.pick
                        DeviceLineRow(model, line, checked, fastest = line.id == fastestId, entryIndex = index,
                            guideId = if (checked && !busy) GuideTargetIds.PICK_SELECTED else null) {
                            m.pick = line.id
                            m.selectionInitialized = true
                        }
                    }
                }
            }
        }
        if (!busy && availableIds.isEmpty()) {
            Column(Modifier.fillMaxWidth().guide(GuideTargetIds.PICK_EMPTY)) {
                DialogDesc(when {
                    model.snapshot.media.retainsResources -> "请先结束当前会话"
                    routesExpired -> "线路已过期，请重新查询"
                    else -> "暂无可用线路"
                }, 0.dp)
                if (!model.snapshot.media.retainsResources) {
                    Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp), contentAlignment = Alignment.CenterStart) {
                        DSmallButton("重新查询") { model.discover(m) }
                    }
                }
            }
        }
        ErrText(m.error ?: state.routeNotice?.message ?: state.notice?.message)
    }
    DesktopRouteButtons(selected != null && !busy && d.canRequestControl && model.snapshot.desktopCanConnect(target, m.pick), model::closeModal) {
        if (m.visible && model.modals.lastOrNull() === m && model.controlTarget(d)?.sameRecord(target) == true &&
            model.snapshot.desktopCanConnect(target, m.pick)) {
            selected?.let { model.startConnect(ConnectTarget(d.name, d.id), it, m.mode) }
        }
    }
}

@Composable
internal fun DesktopRouteButtons(enabled: Boolean, cancel: () -> Unit, connect: () -> Unit) {
    BtnRow {
        DSecondaryButton("取消", Modifier.weight(1f), onClick = cancel)
        DPrimaryButton("连接", Modifier.weight(1f).guide(GuideTargetIds.PICK_CONNECT), enabled = enabled, onClick = connect)
    }
}

@Composable
internal fun DeviceLineRow(
    model: DesktopModel,
    l: DesktopLine,
    selected: Boolean,
    fastest: Boolean,
    entryIndex: Int,
    guideId: String? = null,
    onClick: () -> Unit,
) {
    val c = OreachTheme.colors
    val srcColor = when (l.src) { "official" -> c.srcOfficial; "server" -> c.srcServer; else -> c.srcTs }
    val nameColor = when {
        selected -> c.primary
        l.ok -> c.onSurface
        else -> c.onSurface2
    }
    DHoverBox(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 62.dp)
            .then(if (guideId != null) Modifier.guide(guideId) else Modifier)
            .prototypeEnter(entryIndex, PrototypeEnter.DialogItem),
        shape = RoundedCornerShape(0.dp),
        selected = selected,
        selectedColor = c.primaryWeak,
        enabled = l.ok,
        onClick = onClick,
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 62.dp).padding(horizontal = 24.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(if (l.ok) srcColor else c.off), contentAlignment = Alignment.Center) {
                DIcon("srv", 14.dp, Color.White, 2.2f)
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DTxt(l.name, modifier = Modifier.weight(1f, fill = false), color = nameColor, size = 16.sp,
                        weight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (fastest) {
                        Spacer(Modifier.width(6.dp))
                        DTag("最快", c.good)
                    }
                }
                DTxt(l.sub, modifier = Modifier.padding(top = 2.dp), color = if (selected) c.primary else c.onSurface2,
                    size = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            DRouteReading(model, l)
            Box(Modifier.size(20.dp)) { if (selected) DIcon("check", 20.dp, c.primary, 2.2f) }
        }
    }
}

@Composable
fun ConnectContent(model: DesktopModel, m: ConnectModal) {
    val c = OreachTheme.colors
    val labels = m.path.stages.toMutableList()
    if (labels.size < 4) return
    labels[3] = modeLast(m.mode)
    DialogTitle(if (m.done) "已连接" else if (m.fail) "连接失败" else "正在连接")
    DialogDesc("${m.target.name} · 经 ${m.path.name}（${m.path.label}）")
    Column(Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 10.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        m.pathHint?.let { DTxt(it, color = c.onSurface2, size = 13.sp) }
        labels.forEachIndexed { i, text ->
            val done = m.done || i < m.stage
            val fail = m.fail && i == m.stage
            val run = !done && !fail && i == m.stage
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(if (done) c.good else if (fail) c.poor else Color.Transparent)
                        .then(
                            if (!done && !fail) Modifier.background(Color.Transparent).padding(0.dp)
                            else Modifier
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        done -> DIcon("check", 13.dp, Color.White, 3f)
                        fail -> DIcon("close", 13.dp, Color.White, 3f)
                        run -> DSpinner(22.dp, c.primary)
                        else -> Box(Modifier.size(22.dp).border(2.dp, c.surface3, CircleShape))
                    }
                }
                DTxt(
                    text,
                    color = if (done || run) c.onSurface else if (fail) c.poor else c.onSurface3,
                    size = 15.sp,
                )
            }
        }
    }
    when {
        m.fail -> {
            Box(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 14.dp).clip(RoundedCornerShape(14.dp)).background(c.poor.copy(alpha = 0.12f)).padding(horizontal = 14.dp, vertical = 12.dp)) {
                DTxt(m.failure ?: "连接未完成，请刷新线路后重试。", color = c.poor, size = 13.sp, lineHeight = 20.8.sp)
            }
            if (m.path.src == "official") DialogDesc("官方线路只打洞，不提供中转；如需中转，可尝试支持中继的自有服务器或 Tailscale。")
            val notice = model.snapshot.let { it.media.notice ?: it.connection.notice }
            val retryLabel = when (notice?.takeIf { it.message == m.failure }?.code) {
                "authorization_expired", "session_expired" -> "重新查询线路"
                else -> "切换线路"
            }
            BtnRow {
                DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() }
                DPrimaryButton(retryLabel, Modifier.weight(1f), enabled = !m.busy) {
                    model.reconnect(m)
                }
            }
        }
        m.done -> {
            Box(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 14.dp).clip(RoundedCornerShape(14.dp)).background(if (c.isDark) c.surface3 else c.surface2).padding(horizontal = 14.dp, vertical = 12.dp)) {
                DTxt("已建立加密连接，正在${modeLast(m.mode)}。", color = c.onSurface2, size = 13.sp, lineHeight = 20.8.sp)
            }
            BtnRow {
                DSecondaryButton("断开", Modifier.weight(1f)) { model.closeAllModals() }
            }
        }
        else -> {
            BtnRow {
                DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() }
            }
        }
    }
}
