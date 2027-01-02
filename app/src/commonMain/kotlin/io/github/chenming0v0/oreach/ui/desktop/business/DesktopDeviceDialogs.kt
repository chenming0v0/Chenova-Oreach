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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.alpha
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

/* —— 设备信息 —— */
@Composable
internal fun DeviceInfoContent(model: DesktopModel, m: DeviceInfoModal) {
    val c = OreachTheme.colors
    val d = model.visibleDevices().singleOrNull { m.deviceId in it.memberKeys } ?: model.local.takeIf { it.id == m.deviceId }
    if (d == null) {
        DialogTitle("设备已变化")
        DialogDesc("请返回设备列表重新选择。")
        BtnRow { DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() } }
        return
    }
    DialogTitle(d.name)
    DialogDesc("${when (d.os) { "win" -> "Windows"; "android" -> "Android"; else -> "系统未知" }} · ${d.statusLabel}")
    d.connectionHint(model.snapshot)?.let { DialogDesc(it, 4.dp) }
    val address = model.snapshot.tailnetAddress(d.did, d.profileId)
    if (!d.tailnetNode || address == null) DialogRow("设备 ID", d.did.ifBlank { "准备中" })
    if (address != null) DialogRow("Tailnet IP", address)
    if (d.via.isNotEmpty()) DTxt("设备来源", modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 6.dp),
        color = c.onSurface2, size = 12.5.sp, weight = FontWeight.Medium)
    model.boundKeys(d).forEach { key ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1f, fill = false)) { DeviceSourceTag(model, key) }
            DTxt(if (model.srcOk(key)) model.accountName(key) else "未登录", modifier = Modifier.weight(1f),
                color = if (model.srcOk(key)) c.onSurface else c.onSurface2, size = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    BtnRow {
        if (d.profileId != null && d.profileId != TAILSCALE_IDENTITY) DSecondaryButton("重命名", Modifier.weight(1f)) {
            model.openModal(RenameModal(d.profileId, d.did, d.name))
        }
        DPrimaryButton("完成", Modifier.weight(1f)) { model.closeModal() }
    }
    if (model.snapshot.deviceRevocationTarget(d.id) != null) {
        BtnRow {
            Box(
                Modifier.weight(1f).height(50.dp).clip(RoundedCornerShape(16.dp))
                    .background(c.poor.copy(alpha = 0.14f)).clickable { model.removeDevice(d.id) },
                contentAlignment = Alignment.Center,
            ) {
                DTxt("删除设备", color = c.poor, size = 16.sp, weight = FontWeight.Medium)
            }
        }
    }
}

@Composable
internal fun RenameContent(model: DesktopModel, m: RenameModal) {
    DialogTitle("重命名")
    DialogDesc("更新此账号下的服务端设备名称")
    DialogField("名称", m.value, { if (!m.busy) m.value = it }, "设备名称")
    BtnRow {
        DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() }
        DPrimaryButton("保存", Modifier.weight(1f), enabled = !m.busy && m.profileId != null) {
            val profileId = m.profileId
            if (profileId == null || m.value.isBlank()) m.error = "名称不能为空，且需要有效账号来源"
            else model.submit(m, UiAction.RenameDevice(profileId, m.deviceId, m.value, userConfirmed = true)) {
                model.dismiss(m)
                model.showToast("设备名称已更新")
            }
        }
    }
}

/* —— 更多工具 —— */
@Composable
internal fun ColumnScope.ToolsContent(model: DesktopModel, m: ToolsModal) {
    val c = OreachTheme.colors
    val d = model.visibleDevices().singleOrNull { it.id == m.deviceId }
    DialogTitle("更多工具")
    if (d != null) DialogDesc(d.name)
    if (d == null || d.os != "win" || d.local) {
        DialogDesc("此设备不支持桌面工具。", 4.dp)
        BtnRow { DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() } }
        return
    }
    val tools = listOf(
        Triple("files", "folder", "文件传输"), Triple("term", "terminal", "终端"), Triple("restart", "restart", "重启"),
        Triple("port", "port", "端口映射"), Triple("view", "play", "观看模式"), Triple("wake", "power", "远程开机"),
        Triple("shutdown", "power", "关机"),
    )
    DDialogBody {
        tools.forEachIndexed { index, (key, icon, label) ->
            val enabled = if (key == "wake") !d.online else d.canRequestControl
            val disabledSemantics = if (enabled) Modifier else Modifier.semantics {
                role = Role.Button
                contentDescription = label
                disabled()
            }
            DHoverBox(Modifier.fillMaxWidth().height(66.dp).then(disabledSemantics), shape = RoundedCornerShape(0.dp), enabled = enabled, onClick = if (enabled) {
                {
                    if (key == "view") {
                        model.dismiss(m)
                        model.connectFromDetail(d, "view")
                    } else model.submit(m, UiAction.Unsupported(label))
                }
            } else null) {
                Row(Modifier.fillMaxSize().alpha(if (enabled) 1f else 0.45f).padding(start = 24.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) { DIcon(icon, 22.dp, c.onSurface, 1.7f) }
                    Spacer(Modifier.width(14.dp))
                    DTxt(label, modifier = Modifier.weight(1f), color = c.onSurface, size = 16.sp, weight = FontWeight.Medium)
                    DIcon("chev-r", 18.dp, c.onSurface3, 1.8f)
                }
                if (index > 0) DDivider(Modifier.align(Alignment.TopStart).padding(start = 18.dp))
            }
        }
    }
    ErrText(m.error)
    if (m.busy) DialogDesc("正在处理…", 0.dp)
    BtnRow { DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() } }
}

/* —— 快速启动应用 —— */
@Composable
internal fun AppsContent(model: DesktopModel, m: AppsModal) {
    DialogTitle("选择要添加的快速启动应用")
    DialogDesc("远程应用列表与启动接口当前尚未接入")
    BtnRow { DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() } }
}
