// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

@Composable
internal fun PhonePrivilegePage(state: PhoneUiState, modal: PhoneModal.Privileges) {
    if (modal.closing) { LaunchedEffect(modal) { state.finishDismiss(modal) }; return }
    val controls = LocalUiHostControl.current ?: return
    val status by controls.state.collectAsState()
    LaunchedEffect(controls) { controls.refresh() }
    PrivilegeScreen(status, controls::select, controls::action, controls::setRecoveryEnabled,
        controls::grantRecoveryPermission, controls::openBackgroundSettings, state::pop, controls::setBackgroundEnabled)
}

@Composable
internal fun PrivilegeScreen(status: UiHostControlState, select: (String) -> Unit, action: (String) -> Unit,
                             recovery: (Boolean) -> Unit, grantRecovery: () -> Unit, background: () -> Unit, back: () -> Unit,
                             backgroundListening: (Boolean) -> Unit = {}) {
    val c = OreachTheme.colors
    var showMissing by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(c.bg).safeDrawingPadding()
        .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            PhoneIconButton("chev-l", size = 48.dp, iconSize = 28.dp, label = "返回", onClick = back)
            PText("可用特权", PhoneType.largeTitle, modifier = Modifier.semantics { heading() })
            PText("选择这台设备的远程控制方式", PhoneType.body, c.onSurface.copy(alpha = 0.72f))
            Column(Modifier.fillMaxWidth().selectableGroup().clip(RoundedCornerShape(24.dp)), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                status.items.filter { it.detected || it.id == status.selected || showMissing }.forEach { item ->
                    PrivilegeRow(item, item.id == status.selected, !status.busy) { select(item.id) }
                }
            }
            if (status.items.any { !it.detected && it.id != status.selected })
                PhoneButton(if (showMissing) "收起未检测到的方式" else "添加其他授权方式", Modifier.fillMaxWidth(), primary = false) { showMissing = !showMissing }
            val selected = status.items.firstOrNull { it.id == status.selected }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.surface).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PText(status.summary, PhoneType.body)
                selected?.let {
                    PText(it.detail, PhoneType.small, c.onSurface.copy(alpha = 0.72f))
                    PhoneButton(if (status.busy) "正在处理授权…" else it.action, Modifier.fillMaxWidth(), enabled = !status.busy) { action(it.id) }
                }
            }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.surface).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    PText("后台接收连接 / 开机恢复", PhoneType.cardTitle, modifier = Modifier.weight(1f))
                    PhoneSwitch(status.backgroundEnabled, onToggle = {
                        if (!status.backgroundBusy || status.backgroundEnabled) backgroundListening(!status.backgroundEnabled)
                    }, label = "后台接收连接和开机恢复")
                }
                PText(status.backgroundDetail, PhoneType.small, c.onSurface.copy(alpha = 0.72f))
                if (status.backgroundEnabled && !status.backgroundRunning && !status.backgroundBusy)
                    PhoneButton("恢复后台接收", Modifier.fillMaxWidth(), primary = false) { backgroundListening(true) }
                PText("开启后显示常驻通知，关闭界面仍接收已登录账号的连接。通知中的停止按钮会同时关闭开机恢复。", PhoneType.small, c.onSurface.copy(alpha = 0.72f))
                PhoneButton("后台与电池设置", Modifier.fillMaxWidth(), primary = false, onClick = background)
            }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.surface).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    PText("无障碍自动恢复", PhoneType.cardTitle, modifier = Modifier.weight(1f))
                    PhoneSwitch(status.recoveryEnabled, onToggle = { if (!status.busy || status.recoveryEnabled) recovery(!status.recoveryEnabled) }, label = "无障碍自动恢复")
                }
                PText(status.recoveryDetail, PhoneType.small, c.onSurface.copy(alpha = 0.72f))
                if (!status.recoveryPermission) PhoneButton("授权自动恢复", Modifier.fillMaxWidth(), primary = false,
                    enabled = !status.busy, onClick = grantRecovery)
                if (!status.recoveryPermission) PhoneButton("复制 ADB 授权命令", Modifier.fillMaxWidth(), primary = false) { action("copy_adb") }
                PhoneButton("后台与电池设置", Modifier.fillMaxWidth(), primary = false, onClick = background)
            }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.primary.copy(alpha = 0.12f)).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PText("如何选择？", PhoneType.cardTitle)
                PText("Root、Shizuku 直接控制输入；Dhizuku 配合系统无障碍，普通模式仅使用无障碍。授权按需申请，选择会保留到下次连接。", PhoneType.body)
                PText("Root / Shizuku 的后台共享取决于特权服务当前状态；普通无障碍和 Dhizuku 仍需系统录屏授权。无障碍自动恢复只守护本应用无障碍服务。", PhoneType.small, c.onSurface.copy(alpha = 0.72f))
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun PrivilegeRow(item: UiPrivilegeItem, selected: Boolean, enabled: Boolean, choose: () -> Unit) {
    val c = OreachTheme.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 92.dp)
        .background(if (selected) c.primary.copy(alpha = 0.20f) else c.surface)
        .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = choose)
        .padding(20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        PhoneIcon(item.icon, 26.dp, if (selected) c.primary else c.onSurface.copy(alpha = 0.72f))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            PText(item.title, PhoneType.cardTitle)
            PText(item.status, PhoneType.small, if (item.ready && c.isDark) c.good else c.onSurface.copy(alpha = 0.72f))
        }
        val color = if (selected) c.primary else c.onSurface.copy(alpha = 0.72f)
        Canvas(Modifier.size(24.dp)) {
            drawCircle(color, radius = size.minDimension / 2 - 2.dp.toPx(), style = Stroke(2.dp.toPx()))
            if (selected) drawCircle(color, radius = 5.dp.toPx())
        }
    }
}
