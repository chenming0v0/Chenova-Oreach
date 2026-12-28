// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    var draftSelected by rememberSaveable(status.selected) { mutableStateOf(status.selected) }
    val applied = status.items.firstOrNull { it.id == status.selected }
    val draft = status.items.firstOrNull { it.id == draftSelected } ?: applied
    val hasPendingChange = draft != null && draft.id != status.selected
    val visibleItems = status.items.filter { it.detected || it.id == status.selected || it.id == draftSelected || showMissing }
    val hasHiddenMissing = status.items.any { !it.detected } &&
        (showMissing || status.items.any { !it.detected && it.id != status.selected && it.id != draftSelected })
    val canGrantRecovery = status.items.any { (it.id == "root" || it.id == "shizuku") && it.ready } && !status.busy
    val canToggleRecovery = (status.recoveryPermission || status.recoveryEnabled) && !status.busy
    val bgToggleEnabled = !status.backgroundBusy || status.backgroundEnabled

    Column(Modifier.fillMaxSize().background(c.bg).safeDrawingPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            PhoneIconButton("chev-l", size = 40.dp, iconSize = 26.dp, label = "返回", onClick = back)
            PText("可用特权", PhoneType.dialogTitle.copy(fontSize = 20.sp), modifier = Modifier.semantics { heading() })
        }

        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 34.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 600.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                PhoneCard {
                    Column(Modifier.fillMaxWidth().selectableGroup()) {
                        visibleItems.forEachIndexed { index, item ->
                            if (index > 0) RowDivider(insetStart = 62.dp)
                            PrivilegeOptionRow(
                                item = item,
                                selected = item.id == draft?.id,
                                applied = item.id == status.selected,
                                busy = status.busy,
                                enabled = !status.busy,
                                choose = { draftSelected = item.id },
                            )
                        }
                    }
                    if (hasHiddenMissing) {
                        if (visibleItems.isNotEmpty()) RowDivider(insetStart = 62.dp)
                        PhoneRow(
                            title = if (showMissing) "收起未检测到的方式" else "添加其他授权方式",
                            icon = if (showMissing) "chev-u" else "plus",
                            iconTint = c.onSurface2,
                            enabled = !status.busy,
                            verticalPadding = 11.dp,
                            onClick = { showMissing = !showMissing },
                            end = { ChevronRight() },
                        )
                    }
                }

                draft?.let { current ->
                    val actionTitle = when {
                        status.busy -> "正在处理授权…"
                        current.ready -> "${current.title} 授权管理"
                        else -> current.action
                    }
                    val actionStateText = when {
                        status.busy -> "处理中"
                        current.ready -> "已授权"
                        current.failed -> "未取得"
                        else -> "未授权"
                    }
                    val actionStateColor = when {
                        status.busy -> c.primary
                        current.ready -> c.good
                        current.failed -> c.poor
                        else -> c.onSurface2
                    }
                    val applyLabel = if (hasPendingChange) "应用「${current.title}」" else "已应用 · ${current.title}"
                    val applyHint = if (hasPendingChange) {
                        if (current.ready) "点击应用后，新连接将切换为 ${current.title} 控制输入"
                        else "${current.title}尚未授权，应用后可随时前往授权；未授权前仅观看"
                    } else {
                        status.summary
                    }

                    PhoneCard {
                        PrivilegeActionRow(
                            title = actionTitle,
                            sub = current.detail,
                            titleColor = if (!current.ready && !status.busy) c.primary else c.onSurface,
                            stateText = actionStateText,
                            stateColor = actionStateColor,
                            enabled = !status.busy,
                            onClick = { action(current.id) },
                        )
                        RowDivider(insetStart = 18.dp)
                        Column(
                            Modifier.fillMaxWidth().padding(start = 18.dp, end = 16.dp, top = 14.dp, bottom = 15.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PhoneButton(
                                text = applyLabel,
                                modifier = Modifier.fillMaxWidth(),
                                primary = true,
                                enabled = hasPendingChange && !status.busy,
                            ) { select(current.id) }
                            PText(applyHint, PhoneType.caption, c.onSurface2)
                        }
                    }
                }

                PhoneCard {
                    PrivilegeStaticRow(
                        title = "后台接收连接 / 开机恢复",
                        sub = status.backgroundDetail,
                        subColor = if (status.backgroundEnabled && status.backgroundRunning && !status.backgroundBusy) c.good else c.onSurface2,
                        enabled = bgToggleEnabled,
                        end = {
                            PhoneSwitch(
                                on = status.backgroundEnabled,
                                onToggle = { if (bgToggleEnabled) backgroundListening(!status.backgroundEnabled) },
                                enabled = bgToggleEnabled,
                                label = "后台接收连接和开机恢复",
                            )
                        },
                    )
                    if (status.backgroundEnabled && !status.backgroundRunning && !status.backgroundBusy) {
                        RowDivider(insetStart = 18.dp)
                        PrivilegeActionRow(
                            title = "恢复后台接收",
                            titleColor = c.primary,
                            onClick = { backgroundListening(true) },
                        )
                    }
                    RowDivider(insetStart = 18.dp)
                    PrivilegeStaticRow(
                        title = "无障碍自动恢复",
                        sub = status.recoveryDetail,
                        subColor = if (status.recoveryPermission && status.recoveryEnabled) c.good else c.onSurface2,
                        enabled = canToggleRecovery,
                        end = {
                            PhoneSwitch(
                                on = status.recoveryEnabled,
                                onToggle = { if (canToggleRecovery) recovery(!status.recoveryEnabled) },
                                enabled = canToggleRecovery,
                                label = "无障碍自动恢复",
                            )
                        },
                    )
                    if (!status.recoveryPermission) {
                        RowDivider(insetStart = 18.dp)
                        PrivilegeActionRow(
                            title = "授权自动恢复",
                            stateText = if (canGrantRecovery) "未授权" else "需 Root/Shizuku",
                            stateColor = c.onSurface2,
                            enabled = canGrantRecovery,
                            onClick = grantRecovery,
                        )
                        RowDivider(insetStart = 18.dp)
                        PrivilegeActionRow(
                            title = "复制 ADB 授权命令",
                            onClick = { action("copy_adb") },
                        )
                    }
                    RowDivider(insetStart = 18.dp)
                    PrivilegeActionRow(
                        title = "后台与电池设置",
                        onClick = background,
                    )
                }

                PhoneCard {
                    Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 8.dp)) {
                        PText(
                            "如何选择？",
                            PhoneType.small.copy(fontWeight = FontWeight.Medium),
                            c.onSurface2,
                            modifier = Modifier.padding(bottom = 10.dp),
                        )
                        Box(Modifier.fillMaxWidth().height(1.dp).background(c.divider))
                        PrivilegeHelpItem("Root / Shizuku", "直接控制输入与特权截屏，可一键授予自动恢复权限")
                        Box(Modifier.fillMaxWidth().height(1.dp).background(c.divider))
                        PrivilegeHelpItem("普通无障碍", "仅用无障碍控制输入，仍需录屏授权")
                    }
                }
            }
        }
    }
}

@Composable
private fun PrivilegeOptionRow(
    item: UiPrivilegeItem,
    selected: Boolean,
    applied: Boolean,
    busy: Boolean,
    enabled: Boolean,
    choose: () -> Unit,
) {
    val c = OreachTheme.colors
    val dim = !item.detected && !item.ready
    val iconColor = when {
        selected -> c.primary
        dim -> c.onSurface2
        else -> c.onSurface
    }
    val titleColor = when {
        selected -> c.primary
        dim -> c.onSurface2
        else -> c.onSurface
    }
    val subColor = when {
        item.failed -> c.poor
        selected -> c.primary
        item.ready -> c.good
        else -> c.onSurface2
    }
    val statusText = if (selected && busy) "正在处理授权…" else item.status

    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp)
            .background(if (selected) c.primaryWeak else Color.Transparent)
            .alpha(if (enabled) 1f else 0.42f)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = choose)
            .padding(start = 18.dp, end = 16.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
            PhoneIcon(item.icon, 22.dp, iconColor, 1.7f)
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PText(item.title, PhoneType.rowTitle, titleColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (applied) PhoneTag("当前应用", c.good)
            }
            Spacer(Modifier.height(3.dp))
            PText(statusText, PhoneType.small.copy(fontSize = 13.sp, lineHeight = 18.sp), subColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
            if (selected) PhoneIcon("check", 20.dp, c.primary, 2.2f)
        }
    }
}

@Composable
private fun PrivilegeActionRow(
    title: String,
    sub: String? = null,
    titleColor: Color = OreachTheme.colors.onSurface,
    stateText: String? = null,
    stateColor: Color = OreachTheme.colors.onSurface2,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = OreachTheme.colors
    Pressable(Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.42f), enabled = enabled, scale = 1f, onClick = onClick) { pressed ->
        Row(
            Modifier.fillMaxWidth().heightIn(min = 54.dp)
                .background(if (pressed) c.surfacePressed else Color.Transparent)
                .padding(start = 18.dp, end = 16.dp, top = 11.dp, bottom = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                PText(title, PhoneType.rowTitle, titleColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (sub != null) {
                    Spacer(Modifier.height(3.dp))
                    PText(sub, PhoneType.small.copy(fontSize = 13.sp, lineHeight = 18.sp), c.onSurface2)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (stateText != null) PText(stateText, PhoneType.label, stateColor, maxLines = 1)
                ChevronRight()
            }
        }
    }
}

@Composable
private fun PrivilegeStaticRow(
    title: String,
    sub: String,
    subColor: Color,
    enabled: Boolean = true,
    end: @Composable RowScope.() -> Unit,
) {
    val c = OreachTheme.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp)
            .alpha(if (enabled) 1f else 0.42f)
            .padding(start = 18.dp, end = 16.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            PText(title, PhoneType.rowTitle, c.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(3.dp))
            PText(sub, PhoneType.small.copy(fontSize = 13.sp, lineHeight = 18.sp), subColor)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), content = end)
    }
}

@Composable
private fun PrivilegeHelpItem(title: String, desc: String) {
    val c = OreachTheme.colors
    Column(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        PText(title, PhoneType.labelMedium, c.onSurface)
        PText(desc, PhoneType.caption.copy(lineHeight = 19.sp), c.onSurface2)
    }
}
