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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.theme.dialogShape
import io.github.chenming0v0.oreach.ui.session.PreconnectStreamConfiguration

import androidx.compose.runtime.*
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.*

@Composable
fun DesktopModalHost(model: DesktopModel) {
    val m = model.modals.lastOrNull() ?: return
    val fixed = m is LoginOfficialModal || m is LoginPickModal || m is LoginTsModal || m is OfficialDetailModal ||
        m is TsDetailModal || m is AddServerModal || m is ServerDetailModal || m is AccountModal ||
        m is RouteModal || m is StreamSettingsModal || m is DisplayModal || m is ConnectRouteModal || (m is AssistModal && m.stage == "route") || m is ToolsModal
    key(m) {
        PrototypeModal(visible = m.visible, onDismiss = { model.closeModal() },
            onHidden = { model.finishModal(m) }, desktop = true,
            wide = m is RouteModal || m is ConnectRouteModal || m is AssistModal) {
            Column(Modifier.fillMaxWidth().then(if (fixed) Modifier else Modifier.verticalScroll(rememberScrollState()))) {
                when (m) {
                    is LoginPickModal -> LoginPickContent(model)
                    is LoginOfficialModal -> LoginOfficialContent(model, m)
                    is RegistrationAccountModal -> RegistrationAccountContent(model, m)
                    is OfficialDetailModal -> OfficialDetailContent(model, m)
                    is LoginTsModal -> LoginTsContent(model, m)
                    is TsDetailModal -> TsDetailContent(model, m)
                    is AddServerModal -> AddServerContent(model, m)
                    is ServerDetailModal -> ServerDetailContent(model, m)
                    is AccountModal -> AccountContent(model, m)
                    is RouteModal -> RouteContent(model, m)
                    is DisplayModal -> DisplayContent(model, m)
                    is ConnectRouteModal -> ConnectRouteContent(model, m)
                    is ConnectModal -> ConnectContent(model, m)
                    is StreamSettingsModal -> {
                        val editor = remember(m) { model.preconnectStreamConfiguration(m.device, inspectCurrentAttempt = true) }
                        DialogTitle("画质设置")
                        DialogDesc("${m.device.name} · 下次连接生效", 0.dp)
                        DDialogBody { PreconnectStreamConfiguration(editor, phone = false) }
                        BtnRow {
                            DSecondaryButton("恢复默认", Modifier.weight(1f), enabled = editor.canEdit, onClick = editor::restoreDefaults)
                            DPrimaryButton("完成", Modifier.weight(1f), enabled = !editor.busy, onClick = model::closeModal)
                        }
                    }
                    is DeviceInfoModal -> DeviceInfoContent(model, m)
                    is RevokeDeviceModal -> RevokeDeviceContent(model, m)
                    is RenameModal -> RenameContent(model, m)
                    is ToolsModal -> ToolsContent(model, m)
                    is AppsModal -> AppsContent(model, m)
                    is HowAddModal -> HowAddContent(model)
                    is FavNewModal -> FavNewContent(model, m)
                    is FavoritesModal -> FavoritesContent(model)
                    is RecentModal -> RecentContent(model)
                    is LicensesModal -> LicensesContent(model)
                    is ConfirmModal -> ConfirmContent(model, m)
                    is AssistModal -> AssistContent(model, m)
                }
                if (!fixed) {
                    ErrText(m.error)
                    if (m.busy) DialogDesc("正在处理…", 0.dp)
                }
            }
        }
    }
}

@Composable
internal fun ColumnScope.DDialogBody(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()), content = content)
}

@Composable
internal fun DDialogLink(text: String, onClick: () -> Unit) {
    DTxt(text, color = OreachTheme.colors.primary, size = 14.sp,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 7.dp).clickable(onClick = onClick))
}

@Composable
fun DialogTitle(text: String, accessory: (@Composable () -> Unit)? = null) {
    ReportPrototypeModalTitle(text)
    val inset = if (accessory == null) 24.dp else 52.dp
    Box(Modifier.fillMaxWidth()) {
        DTxt(text, modifier = Modifier.fillMaxWidth().padding(start = inset, end = inset, bottom = 6.dp),
            size = 18.sp, weight = FontWeight.SemiBold, align = TextAlign.Center)
        if (accessory != null) Box(Modifier.align(Alignment.TopEnd).padding(end = 18.dp)) { accessory() }
    }
}

@Composable
fun DialogDesc(text: String, bottom: Dp = 16.dp) {
    DTxt(
        text,
        modifier = Modifier.fillMaxWidth().padding(start = 28.dp, end = 28.dp, top = 4.dp, bottom = bottom),
        color = OreachTheme.colors.onSurface2, size = 13.5.sp, align = TextAlign.Center, lineHeight = 21.6.sp,
    )
}

@Composable
fun DialogField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String = "",
    password: Boolean = false,
    mono: Boolean = false,
) {
    Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 14.dp)) {
        DTxt(label, color = OreachTheme.colors.onSurface2, size = 14.sp, modifier = Modifier.padding(bottom = 8.dp))
        DTextField(value, onChange, placeholder = placeholder, password = password, mono = mono)
    }
}

@Composable
fun ErrText(text: String?) {
    if (text != null) {
        DTxt(text, modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 7.dp), color = OreachTheme.colors.poor, size = 12.5.sp)
    }
}

@Composable
fun BtnRow(top: Dp = 16.dp, content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = top),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
fun DialogRow(k: String, v: String, mono: Boolean = false, description: String? = null, flexibleKey: Boolean = false) {
    val c = OreachTheme.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = if (description == null) Alignment.CenterVertically else Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        DTxt(k, modifier = if (flexibleKey) Modifier.weight(1f) else Modifier.width(72.dp), color = c.onSurface2, size = 14.sp)
        val family = if (mono) OreachTheme.type.monospace else OreachTheme.type.fontFamily
        if (description == null) {
            DTxt(v, modifier = if (flexibleKey) Modifier else Modifier.weight(1f), size = 15.sp, overflow = TextOverflow.Ellipsis, family = family)
        } else {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                DTxt(v, size = 15.sp, family = family)
                DTxt(description, color = c.onSurface2, size = 12.5.sp)
            }
        }
    }
}

@Composable
fun StepDots(step: Int, count: Int = 3) {
    Row(Modifier.fillMaxWidth().padding(bottom = 14.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        repeat(count) { i ->
            Box(
                Modifier
                    .padding(horizontal = 3.dp)
                    .width(if (i + 1 == step) 30.dp else 18.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (i + 1 == step) OreachTheme.colors.primary else OreachTheme.colors.surface3),
            )
        }
    }
}

@Composable
internal fun MethodRow(
    icon: String,
    color: Color,
    title: String,
    sub: String,
    guideId: String? = null,
    onClick: () -> Unit,
) {
    val c = OreachTheme.colors
    DHoverBox(
        Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 24.dp, bottom = 10.dp)
            .then(if (guideId != null) Modifier.guide(guideId) else Modifier),
        shape = RoundedCornerShape(18.dp),
        selected = true,
        selectedColor = if (c.isDark) c.surface3 else c.surface2,
        onClick = onClick,
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(color), contentAlignment = Alignment.Center) {
                DIcon(icon, 18.dp, Color.White, 2f)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                DTxt(title, size = 16.sp, weight = FontWeight.Medium, maxLines = 1)
                DTxt(sub, modifier = Modifier.padding(top = 3.dp), color = c.onSurface2, size = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            DIcon("chev-r", 18.dp, c.onSurface3, 1.8f)
        }
    }
}

/* —— 显示身份 —— */
@Composable
private fun ColumnScope.DisplayContent(model: DesktopModel, m: DisplayModal) {
    val c = OreachTheme.colors
    val ids = model.identities()
    val auto = ids.firstOrNull()
    val value = if (model.displayKey != null && ids.any { it.key == model.displayKey }) model.displayKey else null
    DialogTitle("「我的」页显示")
    DialogDesc("登录多个身份时，选择头部显示哪一个")
    DDialogBody {
        DisplayOption("自动", "官方服务器 > 自有服务器 > Tailscale" + (auto?.let { "（现在是 ${it.name}）" } ?: ""), null, value == null, c.primary) {
            model.submit(m, UiAction.PinIdentity(null))
        }
        ids.forEachIndexed { index, id ->
            val color = when (id.kind) { "official" -> c.srcOfficial; "server" -> c.srcServer; else -> c.srcTs }
            DisplayOption("${id.label} · ${id.name}", "", id.kind, value == id.key, color,
                Modifier.prototypeEnter(index + 1, PrototypeEnter.DialogItem, id.key)) {
                model.submit(m, UiAction.PinIdentity(id.key))
            }
        }
        ErrText(m.error)
    }
    BtnRow { DSecondaryButton("确定", Modifier.weight(1f)) { model.closeModal() } }
}

@Composable
private fun DisplayOption(title: String, sub: String, kind: String?, selected: Boolean, color: Color,
    modifier: Modifier = Modifier.prototypeEnter(kind = PrototypeEnter.DialogItem), onClick: () -> Unit) {
    val c = OreachTheme.colors
    Row(
        modifier.fillMaxWidth().heightIn(min = 62.dp).clickable(onClick = onClick)
            .background(if (selected) c.primaryWeak else Color.Transparent)
            .padding(horizontal = 24.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).background(color), contentAlignment = Alignment.Center) {
            DIcon(if (kind == null) "bolt" else "srv", 14.dp, Color.White, 2.2f)
        }
        Column(Modifier.weight(1f)) {
            DTxt(title, color = if (selected) c.primary else c.onSurface, size = 16.sp, weight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub.isNotEmpty()) DTxt(sub, modifier = Modifier.padding(top = 2.dp), color = if (selected) c.primary else c.onSurface2,
                size = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.size(20.dp)) { if (selected) DIcon("check", 20.dp, c.primary, 2.2f) }
    }
}

/* —— 如何添加设备 —— */
@Composable
private fun HowAddContent(model: DesktopModel) {
    val c = OreachTheme.colors
    DialogTitle("如何添加设备")
    Spacer(Modifier.height(8.dp))
    Column(Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 10.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        listOf(
            "在另一台电脑或手机上安装辰夕易达",
            "登录同一个账号：官方账号、你自己的服务器或 Tailscale 都可以",
            "登录后，在“我的设备”里选择这台设备即可连接",
        ).forEachIndexed { i, text ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(22.dp).clip(RoundedCornerShape(11.dp)).background(c.good), contentAlignment = Alignment.Center) {
                    DTxt("${i + 1}", color = Color.White, size = 13.sp, weight = FontWeight.Medium)
                }
                DTxt(text, size = 15.sp)
            }
        }
    }
    Box(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 14.dp).clip(RoundedCornerShape(14.dp))
        .background(if (c.isDark) c.surface3 else c.surface2).padding(14.dp, 12.dp)) {
        DTxt("一台设备可以同时登录多个账号，连接时挑一条快的线路就行。", color = c.onSurface2, size = 13.sp, lineHeight = 20.8.sp)
    }
    BtnRow { DPrimaryButton("知道了", Modifier.weight(1f)) { model.closeModal() } }
}

/* —— 开源许可 —— */
@Composable
private fun LicensesContent(model: DesktopModel) {
    DialogTitle("开源与许可")
    DialogDesc("本项目永久免费、永久开源，保留全部上游出处与版权声明")
    Column(Modifier.fillMaxWidth()) {
        listOf(
            "MoFo-Remote / 辰夕易达" to "AGPL-3.0",
            "Moonlight" to "GPLv3",
            "Sunshine" to "GPLv3",
            "miuix" to "Apache-2.0",
            "Tailscale" to "BSD-3-Clause",
        ).forEach { (name, license) ->
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                DTxt(name, modifier = Modifier.weight(1f), size = 15.sp)
                DTxt(license, color = OreachTheme.colors.onSurface2, size = 14.sp)
            }
        }
    }
    BtnRow { DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() } }
}

@Composable
private fun ConfirmContent(model: DesktopModel, m: ConfirmModal) {
    DialogTitle(m.title)
    DialogDesc(m.desc)
    BtnRow {
        DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() }
        if (m.danger) {
            Box(
                Modifier.weight(1f).height(50.dp).clip(RoundedCornerShape(16.dp)).background(OreachTheme.colors.poor.copy(alpha = 0.14f)).clickable {
                    model.closeModal()
                    m.onOk()
                },
                contentAlignment = Alignment.Center,
            ) { DTxt(m.okText, color = OreachTheme.colors.poor, size = 16.sp, weight = FontWeight.Medium) }
        } else {
            DPrimaryButton(m.okText, Modifier.weight(1f)) { model.closeModal(); m.onOk() }
        }
    }
}
