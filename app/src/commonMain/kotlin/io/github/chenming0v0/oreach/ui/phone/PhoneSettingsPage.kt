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
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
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

    Column(Modifier.fillMaxSize().background(c.bg).safeDrawingPadding()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PhoneIconButton("chev-l", size = 40.dp, iconSize = 26.dp, label = "返回", onClick = state::pop)
                PText("设置", PhoneType.dialogTitle.copy(fontSize = 20.sp), modifier = Modifier
                    .padding(start = 2.dp).semantics { heading() })
            }

            PhoneCard {
                StaticSettingRow("外观", end = { ThemeSegment(state) })
                PhoneRow(
                    "「我的」页显示", onClick = { state.push(PhoneModal.DisplayPick()) }, divider = true,
                    end = { PText(display, PhoneType.label, c.onSurface2, Modifier.widthIn(max = 140.dp), 1, TextOverflow.Ellipsis); ChevronRight() },
                )
            }

            PhoneCard {
                StaticSettingRow(
                    "被控时保护应用配置", "被远控时锁定应用设置", divider = false,
                    end = { PhoneSwitch(protection.enabled, { state.perform(UiAction.SetHostProtection(!protection.enabled)) },
                        enabled = protection.loaded && !protection.saving, label = "被控时保护应用配置") },
                )
                PhoneRow(
                    "特权管理", onClick = { state.push(PhoneModal.Privileges()) }, divider = true,
                    end = {
                        PText(controlState?.items?.firstOrNull { it.id == controlState?.selected }?.title ?: "普通无障碍", PhoneType.label,
                            c.onSurface2, Modifier.widthIn(max = 132.dp), 1, TextOverflow.Ellipsis)
                        ChevronRight()
                    },
                )
                StaticSettingRow("开机自启", endText = "当前不可用", enabled = false, divider = true)
            }

            PhoneCard {
                val diag = diagnosticState
                StaticSettingRow(
                    "记录诊断日志", if (diag?.enabled == true) "记录中" else diag?.message ?: "未开启",
                    end = { PhoneSwitch(diag?.enabled == true, { diagnostics?.setEnabled(diag?.enabled != true) },
                        enabled = diagnostics != null, label = "记录诊断日志") },
                )
                PhoneRow(
                    "导出诊断日志", sub = if (diag?.hasLogs == true) null else "暂无日志",
                    enabled = diag?.hasLogs == true && diagnostics != null,
                    onClick = { diagnostics?.export() }, divider = true,
                    end = { if (diag?.hasLogs == true) PText("可导出", PhoneType.label, c.onSurface2); ChevronRight() },
                )
            }

            PhoneCard {
                StaticSettingRow("线路测速", endText = "按需测量")
                PhoneRow("开源与许可", onClick = { state.push(PhoneModal.Licenses()) }, divider = true, end = { ChevronRight() })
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
        Modifier.width(116.dp).height(34.dp).clip(RoundedCornerShape(10.dp)).background(c.surface2).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        listOf(ThemeMode.Light, ThemeMode.Dark).forEach { mode ->
            val selected = state.dark == (mode == ThemeMode.Dark)
            Pressable(
                Modifier.weight(1f).height(28.dp).clip(RoundedCornerShape(7.dp))
                    .background(if (selected) c.surface else Color.Transparent),
                scale = .97f, onClick = { state.perform(UiAction.SetTheme(mode)) },
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    PText(mode.label, PhoneType.caption.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal),
                        if (selected) c.onSurface else c.onSurface2, maxLines = 1)
                }
            }
        }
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
        Modifier.fillMaxWidth().heightIn(min = if (sub == null) 60.dp else 68.dp)
            .then(if (divider) Modifier.drawTopDivider() else Modifier)
            .padding(start = 18.dp, end = 16.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            PText(title, PhoneType.rowTitle, if (enabled) c.onSurface else c.onSurface3, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub != null) {
                Spacer(Modifier.height(3.dp))
                PText(sub, PhoneType.small, c.onSurface2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        when {
            end != null -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), content = end)
            endText != null -> PText(endText, if (number) PhoneType.mono else PhoneType.label, c.onSurface2,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun Modifier.drawTopDivider(): Modifier = this.then(Modifier.padding(top = 1.dp))
