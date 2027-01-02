// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.domain.APP_VERSION
import io.github.chenming0v0.oreach.domain.ThemeMode
import io.github.chenming0v0.oreach.ui.integration.LocalUiDiagnostics
import io.github.chenming0v0.oreach.ui.integration.LocalUiHostControl
import io.github.chenming0v0.oreach.ui.integration.UiAction
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

@Composable
internal fun PhoneSettingsPage(state: PhoneUiState, modal: PhoneModal.Settings) {
    if (modal.closing) {
        LaunchedEffect(modal) { state.finishDismiss(modal) }
        return
    }
    val c = OreachTheme.colors
    val ids = state.identities()
    val shown = state.shownIdentity()
    val display = if (state.display == "auto" || ids.none { it.key == state.display }) "自动" else shown?.name.orEmpty()
    val protection = state.snapshot.hostProtection
    val controls = LocalUiHostControl.current
    val controlState by controls?.state?.collectAsState() ?: androidx.compose.runtime.mutableStateOf(null)
    val diagnostics = LocalUiDiagnostics.current
    val diagnosticState by diagnostics?.state?.collectAsState() ?: androidx.compose.runtime.mutableStateOf(null)
    val scroll = rememberScrollState()

    Column(Modifier.fillMaxSize().background(c.bg).safeDrawingPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 10.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PhoneIconButton("chev-l", size = 40.dp, iconSize = 26.dp, tint = c.onSurface, label = "返回", onClick = state::pop)
            PText("设置", PhoneType.dialogTitle.copy(fontSize = 20.sp), modifier = Modifier
                .padding(start = 10.dp).semantics { heading() })
        }

        Column(
            Modifier.widthIn(max = 632.dp).fillMaxWidth().weight(1f).align(Alignment.CenterHorizontally)
                .verticalScroll(scroll).padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 34.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            PhoneCard {
                StaticSettingRow("外观", end = { ThemeSegment(state) })
                SettingsActionRow(
                    "「我的」页显示", onClick = { state.push(PhoneModal.DisplayPick()) }, divider = true,
                    end = { PText(display, PhoneType.label, c.onSurface2, Modifier.widthIn(max = 140.dp), 1, TextOverflow.Ellipsis); ChevronRight() },
                )
            }

            PhoneCard {
                StaticSettingRow(
                    "被控时保护应用配置", protection.error ?: "被远控时锁定应用设置", divider = false,
                    end = { PhoneSwitch(protection.enabled, { state.perform(UiAction.SetHostProtection(!protection.enabled)) },
                        enabled = protection.loaded && !protection.saving, label = "被控时保护应用配置") },
                )
                SettingsActionRow(
                    "特权管理", onClick = { state.push(PhoneModal.Privileges()) }, divider = true,
                    enabled = controls != null,
                    end = {
                        PText(
                            controlState?.items?.firstOrNull { it.id == controlState?.selected }?.title
                                ?: if (controls == null) "当前不可用" else "正在读取…",
                            PhoneType.label, c.onSurface2, Modifier.widthIn(max = 132.dp), 1, TextOverflow.Ellipsis,
                        )
                        ChevronRight()
                    },
                )
                StaticSettingRow("开机自启", endText = "当前不可用", enabled = false, divider = true)
            }

            PhoneCard {
                val diag = diagnosticState
                val diagnosticSub = when {
                    diagnostics == null -> "当前不可用"
                    diag?.message != null -> diag.message
                    diag?.enabled == true -> "记录中"
                    else -> "未开启"
                }
                StaticSettingRow(
                    "记录诊断日志", diagnosticSub,
                    enabled = diagnostics != null,
                    end = { PhoneSwitch(diag?.enabled == true, { diagnostics?.setEnabled(diag?.enabled != true) },
                        enabled = diagnostics != null, label = "记录诊断日志") },
                )
                PhoneActionRow(
                    enabled = diag?.hasLogs == true && diag?.exporting != true && diagnostics != null,
                    onClick = { diagnostics?.export() },
                    divider = true,
                    end = {
                        PText(
                            if (diag?.exporting == true) "正在导出…" else if (diag?.hasLogs == true) "可导出" else "暂无日志",
                            PhoneType.label, c.onSurface2, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        ChevronRight()
                    },
                ) { PText("导出诊断日志", PhoneType.rowTitle, if (diagnostics != null) c.onSurface else c.onSurface3, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }

            PhoneCard {
                StaticSettingRow("线路测速", endText = "按需测量")
                SettingsActionRow("开源与许可", onClick = { state.push(PhoneModal.Licenses()) }, divider = true, end = { ChevronRight() })
                StaticSettingRow("版本", endText = "$APP_VERSION · AGPL-3.0", divider = true, number = true)
            }

            ErrorText(state.snapshot.preferenceError ?: state.actionError)
        }
    }
}

@Composable
private fun ThemeSegment(state: PhoneUiState) {
    val c = OreachTheme.colors
    Row(
        Modifier.width(116.dp).heightIn(min = 34.dp).clip(RoundedCornerShape(10.dp)).background(
            if (c.isDark) Color.White.copy(alpha = .06f) else c.surface2,
        ).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        listOf(ThemeMode.Light, ThemeMode.Dark).forEach { mode ->
            val selected = state.dark == (mode == ThemeMode.Dark)
            Box(
                Modifier.weight(1f).heightIn(min = 28.dp).shadow(if (selected) 2.dp else 0.dp, RoundedCornerShape(7.dp))
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (selected) (if (c.isDark) c.surface3 else c.surface) else Color.Transparent)
                    .semantics { role = Role.RadioButton; this.selected = selected }
                    .clickable { state.perform(UiAction.SetTheme(mode)) },
                contentAlignment = Alignment.Center,
            ) {
                PText(mode.label, PhoneType.caption.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                    if (selected) c.onSurface else c.onSurface2, maxLines = 1)
            }
        }
    }
}

@Composable
private fun SettingsActionRow(
    title: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    divider: Boolean = false,
    end: (@Composable RowScope.() -> Unit)? = null,
) {
    PhoneActionRow(enabled, onClick, divider, end) {
        PText(title, PhoneType.rowTitle, OreachTheme.colors.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PhoneActionRow(
    enabled: Boolean,
    onClick: () -> Unit,
    divider: Boolean,
    end: (@Composable RowScope.() -> Unit)? = null,
    title: @Composable () -> Unit,
) {
    val c = OreachTheme.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 54.dp)
            .graphicsLayer(alpha = if (enabled) 1f else .42f)
            .drawBehind { if (divider) drawRect(c.divider, topLeft = Offset(18.dp.toPx(), 0f), size = Size((size.width - 18.dp.toPx()).coerceAtLeast(0f), 1.dp.toPx())) }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(start = 18.dp, end = 16.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.weight(1f)) { title() }
        if (end != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), content = end)
    }
}

@Composable
private fun StaticSettingRow(
    title: String,
    sub: String? = null,
    endText: String? = null,
    enabled: Boolean = true,
    divider: Boolean = false,
    number: Boolean = false,
    end: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = OreachTheme.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp)
            .graphicsLayer(alpha = if (enabled) 1f else .42f)
            .drawBehind { if (divider) drawRect(c.divider, topLeft = Offset(18.dp.toPx(), 0f), size = Size((size.width - 18.dp.toPx()).coerceAtLeast(0f), 1.dp.toPx())) }
            .padding(start = 18.dp, end = 16.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.weight(1f)) {
            PText(title, PhoneType.rowTitle, c.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub != null) {
                Spacer(Modifier.height(3.dp))
                PText(sub, PhoneType.small.copy(fontSize = 13.sp, lineHeight = 18.sp), c.onSurface2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        when {
            end != null -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), content = end)
            endText != null -> PText(endText, if (number) PhoneType.label.copy(fontFeatureSettings = "tnum") else PhoneType.label, c.onSurface2,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
