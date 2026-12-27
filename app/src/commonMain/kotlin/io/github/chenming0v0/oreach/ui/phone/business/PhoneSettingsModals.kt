// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

import androidx.compose.runtime.*
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.*

@Composable
internal fun SettingsModal(state: PhoneUiState) {
    val c = OreachTheme.colors
    val shown = state.shownIdentity()
    val ids = state.identities()
    val label = if (state.display == "auto" || ids.none { it.key == state.display }) "自动" else shown?.name.orEmpty()
    BusinessDialog(onDismiss = { state.pop() }) {
        DialogTitle("设置")
        Spacer(Modifier.height(8.dp))
        DialogBody {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PText("外观", PhoneType.body, modifier = Modifier.weight(1f))
                Row(Modifier.width(150.dp).background(if (c.isDark) c.surface3 else c.surface2, RoundedCornerShape(12.dp)).padding(3.dp)) {
                    listOf(ThemeMode.Light, ThemeMode.Dark).forEach { mode ->
                        val text = mode.label
                        val selected = state.dark == (mode == ThemeMode.Dark)
                        Pressable(
                            Modifier.weight(1f).height(28.dp)
                                .then(if (selected) Modifier.prototypeSegmentGlow() else Modifier)
                                .clip(RoundedCornerShape(9.dp))
                                .background(if (selected) c.primary else Color.Transparent),
                            scale = 0.97f,
                            onClick = { state.perform(UiAction.SetTheme(mode)) },
                        ) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                PText(text, PhoneType.caption.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal), if (selected) Color.White else c.onSurface2)
                            }
                        }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable { state.push(PhoneModal.DisplayPick()) }.padding(start = 24.dp, end = 20.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PText("「我的」页显示", PhoneType.body, modifier = Modifier.weight(1f))
                PText(label, PhoneType.label, c.onSurface2, Modifier.widthIn(max = 140.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                ChevronRight()
            }
            SettingsInfo("线路测速", "按需测量，显示实际结果")
            SettingsInfo("开机自启", "当前不可用")
            SettingsInfo("版本", "$APP_VERSION · AGPL-3.0")
            val protection = state.snapshot.hostProtection
            Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 24.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f)) {
                    PText("被控时保护应用配置", PhoneType.body)
                    PText(protection.error ?: "被远控时显示保护界面，阻止修改应用设置", PhoneType.small, c.onSurface2)
                }
                PhoneSwitch(protection.enabled, onToggle = { state.perform(UiAction.SetHostProtection(!protection.enabled)) },
                    enabled = protection.loaded && !protection.saving, label = "被控时保护应用配置")
            }
            HostControlSettings(state)
            DiagnosticSettings()
            ErrorText(state.snapshot.preferenceError ?: state.actionError)
        }
        DialogButtons {
            PhoneButton("关闭", Modifier.weight(1f), primary = false) { state.pop() }
        }
    }
}

@Composable
private fun SettingsInfo(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PText(label, PhoneType.body, modifier = Modifier.weight(1f))
        PText(value, PhoneType.label, OreachTheme.colors.onSurface2)
    }
}

@Composable
internal fun LicensesModal(state: PhoneUiState) {
    val c = OreachTheme.colors
    val items = listOf(
        "MoFo-Remote / 辰夕易达" to "AGPL-3.0",
        "Moonlight" to "GPLv3",
        "Sunshine" to "GPLv3",
        "Shizuku API" to "MIT",
        "Dhizuku API" to "MIT",
        "libsu" to "Apache-2.0",
        "miuix" to "Apache-2.0",
        "Tailscale" to "BSD-3-Clause",
    )
    BusinessDialog(onDismiss = { state.pop() }) {
        DialogTitle("开源与许可")
        DialogDesc("本项目永久免费、永久开源，保留全部上游出处与版权声明")
        DialogBody {
            items.forEach { (name, license) ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PText(name, PhoneType.body, modifier = Modifier.weight(1f))
                    PText(license, PhoneType.label, c.onSurface2)
                }
            }
        }
        DialogButtons {
            PhoneButton("关闭", Modifier.weight(1f), primary = false) { state.pop() }
        }
    }
}

@Composable
internal fun HowAddModal(state: PhoneUiState) {
    val c = OreachTheme.colors
    val steps = listOf(
        "在另一台电脑或手机上安装辰夕易达",
        "登录同一个账号：官方账号、你自己的服务器或 Tailscale 都可以",
        "两台设备登录同一账号，选择设备即可连接",
    )
    BusinessDialog(onDismiss = { state.pop() }) {
        DialogTitle("如何添加设备")
        Spacer(Modifier.height(8.dp))
        Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            steps.forEachIndexed { index, text ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(22.dp).clip(CircleShape).background(c.good), contentAlignment = Alignment.Center) {
                        PText("${index + 1}", PhoneType.caption, Color.White)
                    }
                    PText(text, PhoneType.body)
                }
            }
        }
        Box(Modifier.padding(horizontal = 24.dp, vertical = 10.dp)) {
            NoticeBox("一台设备可以同时登录多个账号，连接时挑一条快的线路就行。")
        }
        DialogButtons {
            PhoneButton("知道了", Modifier.weight(1f)) { state.pop() }
        }
    }
}
