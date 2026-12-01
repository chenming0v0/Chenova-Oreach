// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.theme.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.domain.ThemeMode

@Composable
fun SettingsPage(model: DesktopModel) {
    val c = OreachTheme.colors
    DPageColumn {
        DPageTitle("设置", desktopStyle = true, bottom = 14.dp)
        Box(Modifier.fillMaxWidth()) {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(1.dp).background(c.divider))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(26.dp)) {
                listOf("general" to "常规", "route" to "线路", "safe" to "安全", "about" to "关于").forEach { (key, label) ->
                    val on = model.settingsTab == key
                    Box(Modifier.clickable { model.settingsTab = key }) {
                        Box {
                            DTxt(label, color = if (on) c.onSurface else c.onSurface2, size = 15.sp, lineHeight = 20.sp,
                                weight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.padding(top = 8.dp, bottom = 12.dp))
                            Box(Modifier.align(Alignment.BottomCenter).width(22.dp).height(3.dp).clip(RoundedCornerShape(2.dp))
                                .background(if (on) c.primary else androidx.compose.ui.graphics.Color.Transparent))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Column(Modifier.fillMaxWidth().prototypeEnter(sequenceKey = model.settingsTab), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (model.settingsTab) {
                "general" -> {
                    SystemSettingRow(model.systemSettings, DesktopSystemSetting.AutoStart, "power", "开机自动启动",
                        "登录 Windows 后自动启动")
                    SystemSettingRow(model.systemSettings, DesktopSystemSetting.PreventSleep, "bolt", "防止电脑休眠",
                        "应用运行时阻止空闲休眠，仍可手动休眠")
                    SettingRow("refresh", "自动更新", "空闲时自动更新，不打扰正在进行的远控", toggle = model.prefs.autoupdate, onToggle = { model.prefs = model.prefs.copy(autoupdate = it) })
                    SettingRow("image", "外观", null, trailing = { ThemeSegment(model) })
                    val shown = model.shownIdentity()
                    SettingRow(
                        "me", "显示哪个身份", "默认按 官方服务器 > 自有服务器 > Tailscale",
                        trailing = { DSmallButton(if (model.displayKey == null || shown == null) "自动" else shown.name) { model.openModal(DisplayModal()) } },
                    )
                }
                "route" -> {
                    val cur = model.currentLine()
                    SettingRow(
                        "route", "默认线路",
                        if (cur != null) "${cur.name} · ${if (cur.src == "official") "官方服务器" else if (cur.src == "server") "自有服务器" else "Tailscale"}${if (model.isAuto()) "（自动）" else ""}" else "登录后可选",
                        trailing = { DSmallButton("选择") { model.openModal(RouteModal()) } },
                    )
                    SettingRow("bolt", "自动测速", "定时测速设置当前尚未接入", toggle = model.prefs.autoMeasure, onToggle = { model.prefs = model.prefs.copy(autoMeasure = it) })
                    SettingRow("server", "打洞失败时自动改走中继", "只对支持中继的线路生效，官方线路除外", toggle = model.prefs.autoRelay, onToggle = { model.prefs = model.prefs.copy(autoRelay = it) })
                    SettingRow(
                        "shield", "接受官方转交", "在每台自建服务器的详情里单独设置",
                        trailing = { DSmallButton("线路与登录") { model.view = DesktopView.Servers } },
                    )
                }
                "safe" -> {
                    SettingRow("lock", "远控结束后被控端自动锁屏", null, toggle = model.prefs.lockAfter, onToggle = { model.prefs = model.prefs.copy(lockAfter = it) })
                    SettingRow("volume", "被控端静音运行", "被控端设为静音，控制端仍能听到声音", toggle = model.prefs.mute, onToggle = { model.prefs = model.prefs.copy(mute = it) })
                    SettingRow("eye-off", "防窥模式", "远控时关闭被控端显示屏", toggle = model.prefs.privacy, onToggle = { model.prefs = model.prefs.copy(privacy = it) })
                    SettingRow("key", "证书指纹变化时提醒", "防止服务器被静默替换，始终开启", toggle = true, onToggle = { model.showToast("这一项始终开启") })
                }
                else -> {
                    SettingRow(
                        "info", "版本", "引擎 ${model.snapshot.connection.info?.version ?: "未加载"} · AGPL-3.0",
                        trailing = { DSmallButton("检查更新") { model.unsupported("检查更新") } },
                    )
                    SettingRow(
                        "code", "开源与许可", "Moonlight、Sunshine、miuix、Tailscale 等上游声明",
                        trailing = { DSmallButton("查看") { model.openModal(LicensesModal()) } },
                    )
                }
            }
        }
    }
}

@Composable
private fun SystemSettingRow(settings: DesktopSystemSettingsState, key: DesktopSystemSetting,
    icon: String, title: String, description: String) {
    val state = settings[key]
    val value = state.value
    val c = OreachTheme.colors
    val detail = listOfNotNull(value.error, value.unavailableReason, value.detail).joinToString("；")
    SettingRow(icon, title, detail.ifEmpty { description }, descriptionLines = 4, trailing = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                state.busy -> DTxt("处理中…", color = c.onSurface2, size = 13.5.sp)
                value.unavailableReason != null -> DTxt("不可用", color = c.onSurface2, size = 13.5.sp)
                value.enabled == null -> DTxt("未确认", color = c.onSurface2, size = 13.5.sp)
                else -> {
                    DTxt(if (value.enabled) "开" else "关", color = c.onSurface2, size = 13.5.sp)
                    DSwitch(value.enabled, { settings.set(key, it) })
                }
            }
            if (!state.busy && (value.error != null || value.unavailableReason != null || value.enabled == null)) {
                DSmallButton("刷新") { settings.refresh(key) }
            }
        }
    })
}

@Composable
private fun SettingRow(
    icon: String,
    title: String,
    desc: String?,
    toggle: Boolean? = null,
    onToggle: (Boolean) -> Unit = {},
    trailing: @Composable () -> Unit = {},
    descriptionLines: Int = 2,
) {
    val c = OreachTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 70.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(c.surface)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(26.dp), contentAlignment = Alignment.Center) { DIcon(icon, 22.dp, c.onSurface, 1.7f) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            DTxt(title, size = 15.sp, weight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (desc != null) DTxt(desc, modifier = Modifier.padding(top = 4.dp), color = c.onSurface2, size = 12.5.sp, maxLines = descriptionLines, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(10.dp))
        if (toggle != null) {
            DTxt(if (toggle) "开" else "关", color = c.onSurface2, size = 13.5.sp, modifier = Modifier.padding(end = 10.dp))
            DSwitch(toggle, onToggle)
        } else {
            trailing()
        }
    }
}

@Composable
private fun ThemeSegment(model: DesktopModel) {
    val c = OreachTheme.colors
    val modes = if (model.snapshot.theme == ThemeMode.System) {
        listOf(ThemeMode.Light to "浅色", ThemeMode.Dark to "深色", ThemeMode.System to "跟随系统")
    } else {
        listOf(ThemeMode.Light to "浅色", ThemeMode.Dark to "深色")
    }
    Row(
        Modifier
            .width(if (modes.size == 3) 220.dp else 140.dp)
            .height(34.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(c.surface2)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        modes.forEach { (mode, label) ->
            val on = model.snapshot.theme == mode
            Box(
                Modifier
                    .weight(1f)
                    .height(28.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (on) c.primary else androidx.compose.ui.graphics.Color.Transparent)
                    .clickable { model.perform(UiAction.SetTheme(mode)) },
                contentAlignment = Alignment.Center,
            ) {
                DTxt(label, color = if (on) c.onPrimary else c.onSurface2, size = 12.5.sp, weight = if (on) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
    }
}
