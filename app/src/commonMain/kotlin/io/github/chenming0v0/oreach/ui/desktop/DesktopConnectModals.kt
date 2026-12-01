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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.session.PreconnectStreamConfiguration

internal fun UiSnapshot.desktopCanConnect(device: io.github.chenming0v0.oreach.domain.SavedDevice, routeId: String?): Boolean =
    !media.retainsResources && connection.canConnectRoute(device, routeId, nowMillis)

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
fun ConnectRouteContent(model: DesktopModel, m: ConnectRouteModal) {
    val c = OreachTheme.colors
    val d = model.device(m.deviceId) ?: m.target?.let(model::desktopTarget)
    val state = model.snapshot.connection
    val target = m.target ?: model.savedDevice(m.deviceId)
    val stream = remember(model, m, target?.trustKey) { model.preconnectStreamConfiguration(target) }
    LaunchedEffect(m) { if (!m.requested) model.discover(m) }
    DialogTitle("${modeLabel(m.mode)} · 选择线路")
    if (d == null) {
        DialogDesc("设备已移除，请重新选择")
        BtnRow { DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() } }
        return
    }
    val matching = state.selectedDevice?.trustKey == d.id && state.routeTarget == d.did
    val lines = if (matching) model.lines().filter { it.targetDeviceId == d.did &&
        (if (it.src == "ts") d.profileId == io.github.chenming0v0.oreach.domain.TAILSCALE_IDENTITY else it.serverId == d.profileId) } else emptyList()
    val busy = m.busy || state.routesBusy
    val selected = lines.firstOrNull { it.id == m.pick && it.ok }
    DialogDesc("${d.name} · ${model.keyLabel(d.via.firstOrNull().orEmpty())}", 4.dp)
    Column(Modifier.fillMaxWidth().guide(GuideTargetIds.PICK_GROUP)) {
        if (busy) Row(Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DSpinner(22.dp, c.primary); DTxt("正在查询真实候选线路…", size = 14.sp)
        }
        lines.forEach { line ->
            DeviceLineRow(model, line, line.id == m.pick, fastest = false,
                guideId = if (line.id == m.pick) GuideTargetIds.PICK_SELECTED else null) { m.pick = line.id }
        }
        if (!busy && lines.isEmpty()) DialogDesc("暂无可用候选，请检查登录和设备监听状态", 0.dp)
    }
    ErrText(state.routeNotice?.message ?: state.notice?.message)
    if (m.pick != null && selected == null) ErrText("所选线路已失效，请刷新后重新选择")
    PreconnectStreamConfiguration(stream, enabled = !busy)
    BtnRow {
        DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() }
        DSecondaryButton("刷新", Modifier.weight(1f), enabled = !busy) { model.discover(m) }
        DPrimaryButton("连接", Modifier.weight(1f).guide(GuideTargetIds.PICK_CONNECT),
            enabled = selected != null && !busy && !stream.busy && target != null && model.snapshot.desktopCanConnect(target, m.pick)) {
            if (target != null && model.snapshot.desktopCanConnect(target, m.pick)) {
                selected?.let { model.startConnect(ConnectTarget(d.name, d.id), it, m.mode) }
            }
        }
    }
}

@Composable
private fun DeviceLineRow(
    model: DesktopModel,
    l: DesktopLine,
    selected: Boolean,
    fastest: Boolean,
    guideId: String? = null,
    onClick: () -> Unit,
) {
    val c = OreachTheme.colors
    val srcColor = when (l.src) { "official" -> c.srcOfficial; "server" -> c.srcServer; else -> c.srcTs }
    DHoverBox(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 62.dp)
            .then(if (guideId != null) Modifier.guide(guideId) else Modifier),
        shape = RoundedCornerShape(0.dp),
        selected = selected,
        selectedColor = c.primary.copy(alpha = 0.12f),
        enabled = l.ok,
        onClick = if (l.ok) onClick else null,
    ) {
        Row(
            Modifier.fillMaxSize().background(if (selected) c.primary.copy(alpha = 0.12f) else Color.Transparent).padding(horizontal = 24.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(if (l.ok) srcColor else c.off), contentAlignment = Alignment.Center) {
                DIcon("srv", 14.dp, Color.White, 2.2f)
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DTxt(l.name, color = if (selected) c.primary else c.onSurface, size = 16.sp, weight = FontWeight.Medium, maxLines = 1)
                    if (fastest) {
                        Spacer(Modifier.width(6.dp))
                        DTag("最快", c.good)
                    }
                }
                DTxt(if (l.offline) "服务器离线" else l.sub, modifier = Modifier.padding(top = 2.dp), color = if (selected) c.primary else c.onSurface2, size = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            DTxt(l.latencyLabel, color = c.onSurface2, size = 12.sp)
            if (selected) DIcon("check", 20.dp, c.primary, 2.2f)
        }
    }
}

@Composable
fun ConnectContent(model: DesktopModel, m: ConnectModal) {
    val c = OreachTheme.colors
    val target = model.savedDevice(m.target.deviceId)
    val stream = remember(model, m, target?.trustKey) { model.preconnectStreamConfiguration(target, inspectCurrentAttempt = true) }
    val labels = m.path.stages.toMutableList()
    if (labels.size < 4) return
    if (m.relay) labels[1] = m.path.relayText
    labels[3] = if (m.done) modeLast(m.mode) else "等待首帧呈现"
    DialogTitle(if (m.done) "已连接" else if (m.fail) "连接失败" else "正在连接")
    DialogDesc("${m.target.name} · 经 ${m.path.name}（${m.path.label}）")
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        labels.forEachIndexed { i, text ->
            val done = m.done || (i < m.stage && !m.fail)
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
                        else -> Box(Modifier.size(22.dp).clip(CircleShape).background(c.surface3))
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
                DTxt(m.failure ?: "连接未完成，请刷新线路后重试。", color = c.poor, size = 13.sp)
            }
            PreconnectStreamConfiguration(stream, failed = true, enabled = !m.busy)
            BtnRow {
                DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() }
                DPrimaryButton("切换线路", Modifier.weight(1f), enabled = !m.busy && !stream.busy) {
                    model.reconnect(m)
                }
            }
        }
        m.done -> {
            Box(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 14.dp).clip(RoundedCornerShape(14.dp)).background(c.surface3).padding(horizontal = 14.dp, vertical = 12.dp)) {
                DTxt("已建立加密连接，正在${modeLast(m.mode)}。", color = c.onSurface2, size = 13.sp)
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
