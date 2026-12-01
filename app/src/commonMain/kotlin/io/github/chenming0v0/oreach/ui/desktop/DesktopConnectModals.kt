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
import kotlinx.coroutines.delay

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
    val d = model.device(m.deviceId) ?: return
    val best = model.fastest(d)
    val pick = m.pick?.takeIf { model.line(it)?.ok == true } ?: model.defaultPick(d)
    DialogTitle("${modeLabel(m.mode)} · 选择线路")
    DialogDesc("${d.name} 绑定了 ${d.via.size} 个账号，下面是你已登录的线路", 4.dp)
    Column(Modifier.fillMaxWidth()) {
        model.boundKeys(d).forEachIndexed { index, key ->
            val ok = model.srcOk(key)
            val lines = model.lines().filter { it.srcKey == key }
            Column(
                Modifier
                    .fillMaxWidth()
                    .then(if (index == 0) Modifier.guide(GuideTargetIds.PICK_GROUP) else Modifier),
            ) {
                Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    DTxt(model.keyLabel(key), color = c.onSurface2, size = 12.5.sp, weight = FontWeight.Medium)
                    Spacer(Modifier.weight(1f))
                    DTxt(if (ok) model.accountName(key) else "未登录", color = c.onSurface2, size = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (ok && lines.isNotEmpty()) {
                    lines.forEach { l ->
                        DeviceLineRow(
                            model, l,
                            selected = l.id == pick,
                            fastest = best?.id == l.id,
                            guideId = if (l.id == pick) GuideTargetIds.PICK_SELECTED else null,
                        ) { m.pick = l.id }
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth().clickable { model.openModal(model.keyLogin(key)) }.padding(horizontal = 24.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Box(Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(c.off)) {}
                        Column(Modifier.weight(1f)) {
                            DTxt("未登录", size = 16.sp, weight = FontWeight.Medium)
                            DTxt("这台设备也绑定了${model.keyLabel(key)}，登录后可多一条路", modifier = Modifier.padding(top = 2.dp), color = c.onSurface2, size = 12.5.sp)
                        }
                        DTxt("去登录", color = c.primary, size = 14.sp, weight = FontWeight.Medium)
                    }
                }
            }
        }
    }
    BtnRow {
        DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() }
        DPrimaryButton("连接", Modifier.weight(1f).guide(GuideTargetIds.PICK_CONNECT), enabled = pick != null) {
            val line = model.line(pick)
            if (line != null) {
                model.closeModal()
                model.startConnect(ConnectTarget(d.name, d.id, d.natHard), line, m.mode)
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
            DLatency(model, l)
            if (selected) DIcon("check", 20.dp, c.primary, 2.2f)
        }
    }
}

@Composable
fun ConnectContent(model: DesktopModel, m: ConnectModal) {
    val c = OreachTheme.colors
    val labels = m.path.stages.toMutableList()
    if (labels.size < 4) return
    if (m.relay) labels[1] = m.path.relayText
    labels[3] = modeLast(m.mode)
    LaunchedEffect(m) {
        while (!m.done && !m.fail) {
            delay(800)
            model.tickConnect(m)
        }
        if (m.done) {
            delay(700)
            if (model.modals.lastOrNull() === m) model.openSession(m)
        }
    }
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
                DTxt("官方线路只打洞、不中转，换自有服务器或 Tailscale 再试。", color = c.poor, size = 13.sp)
            }
            BtnRow {
                DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() }
                DPrimaryButton("切换线路", Modifier.weight(1f)) {
                    model.closeAllModals()
                    if (m.target.deviceId != null) model.openModal(ConnectRouteModal(m.target.deviceId, m.mode, null))
                    else model.openModal(RouteModal())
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
