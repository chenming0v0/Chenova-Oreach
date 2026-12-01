// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

@Composable
fun DesktopPopoverHost(model: DesktopModel) {
    val pop = model.popover ?: return
    val c = OreachTheme.colors
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().clickable { model.popover = null })
        when (pop.kind) {
            DesktopPopoverKind.Screen -> PopoverCard(300.dp, 52.dp, 273.dp) { ScreenMenu(model) }
            DesktopPopoverKind.Notice -> PopoverCard(300.dp, 52.dp, 231.dp) { NoticeMenu() }
            DesktopPopoverKind.Account -> PopoverCard(300.dp, 52.dp, 189.dp) { AccountMenu(model) }
            DesktopPopoverKind.Menu -> PopoverCard(200.dp, 52.dp, 147.dp) { MainMenu(model) }
            DesktopPopoverKind.DeviceMenu -> PopoverCard(200.dp, 118.dp, 44.dp) { DeviceMenu(model, pop.deviceId) }
            DesktopPopoverKind.ControlCenter -> ControlCenterPopover(model)
        }
    }
}

@Composable
private fun PopoverCard(width: Dp, top: Dp, end: Dp, content: @Composable ColumnScopeLike.() -> Unit) {
    val c = OreachTheme.colors
    Column(
        Modifier
            .padding(top = top, end = end)
            .width(width)
            .clip(RoundedCornerShape(14.dp))
            .background(c.dialog)
            .border(1.dp, c.divider, RoundedCornerShape(14.dp))
            .clickable { }
            .padding(6.dp),
        content = content,
    )
}

typealias ColumnScopeLike = androidx.compose.foundation.layout.ColumnScope

@Composable
fun PopoverItem(
    icon: String,
    label: String,
    end: String? = null,
    danger: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = OreachTheme.colors
    DHoverBox(
        Modifier.fillMaxWidth().height(38.dp),
        shape = RoundedCornerShape(9.dp),
        enabled = enabled,
        onClick = if (enabled) onClick else null,
    ) {
        Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DIcon(icon, 18.dp, if (!enabled) c.onSurface3 else if (danger) c.poor else c.onSurface, 1.7f)
            DTxt(label, modifier = Modifier.weight(1f), color = if (!enabled) c.onSurface3 else if (danger) c.poor else c.onSurface, size = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (end != null) DTxt(end, color = c.onSurface2, size = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun PopHead(title: String, desc: String? = null) {
    val c = OreachTheme.colors
    Column(Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 6.dp)) {
        DTxt(title, size = 15.sp, weight = FontWeight.SemiBold)
        if (desc != null) DTxt(desc, modifier = Modifier.padding(top = 4.dp), color = c.onSurface2, size = 12.5.sp)
    }
}

@Composable
private fun PopSection(text: String) {
    DTxt(text, modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 4.dp), color = OreachTheme.colors.onSurface2, size = 12.sp)
}

@Composable
private fun PopEmpty(text: String) {
    DTxt(text, modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 10.dp), color = OreachTheme.colors.onSurface2, size = 13.sp)
}

@Composable
private fun PopSep() {
    Box(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp).height(1.dp).background(OreachTheme.colors.divider))
}

@Composable
private fun ScreenMenu(model: DesktopModel) {
    val c = OreachTheme.colors
    val phones = model.visibleDevices().filter { it.os == "android" }
    PopHead("手机作副屏", "把登录同一账号的手机或平板扩展成这台电脑的触控副屏。")
    if (phones.isEmpty()) {
        PopEmpty("登录后会列出你的手机和平板")
    } else {
        val online = phones.filter { it.online }
        val offline = phones.filter { !it.online }
        PopSection("可连接设备")
        if (online.isNotEmpty()) {
            online.forEach { d -> ScreenDeviceRow(model, d, true) }
        } else {
            PopEmpty("暂无")
        }
        PopSection("其他设备")
        if (offline.isNotEmpty()) {
            offline.forEach { d -> ScreenDeviceRow(model, d, false) }
        } else {
            PopEmpty("暂无")
        }
    }
    PopSep()
    PopoverItem("window", "布局方向") { model.showToast("副屏布局将在连接后可用") }
}

@Composable
private fun ScreenDeviceRow(model: DesktopModel, d: DesktopDevice, online: Boolean) {
    val c = OreachTheme.colors
    DHoverBox(
        Modifier.fillMaxWidth().height(38.dp),
        shape = RoundedCornerShape(9.dp),
        enabled = online,
        onClick = if (online) {
            { model.showToast("已把 ${d.name} 作为副屏") }
        } else null,
    ) {
        Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DIcon("android", 18.dp, if (online) c.onSurface else c.onSurface3, 1.8f)
            DTxt(d.name, modifier = Modifier.weight(1f), color = if (online) c.onSurface else c.onSurface3, size = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            DTxt(if (online) "可连接" else "离线", color = c.onSurface2, size = 12.5.sp)
        }
    }
}

@Composable
private fun NoticeMenu() {
    val c = OreachTheme.colors
    PopHead("通知")
    listOf(
        Triple("shield", "chen-nas 的证书指纹已核对", "今天 09:10"),
        Triple("server", "la-relay 已离线 2 小时", "今天 14:02"),
        Triple("bolt", "辰夕易达 0.2.1 可以更新", "昨天"),
    ).forEach { (icon, text, time) ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 9.dp), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DIcon(icon, 18.dp, c.onSurface, 1.7f)
            Column {
                DTxt(text, size = 14.sp)
                DTxt(time, modifier = Modifier.padding(top = 2.dp), color = c.onSurface2, size = 12.sp)
            }
        }
    }
}

@Composable
private fun AccountMenu(model: DesktopModel) {
    val c = OreachTheme.colors
    val id = model.shownIdentity()
    if (id == null) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DCatAvatar(40.dp, empty = true)
            Column {
                DTxt("未登录", size = 15.sp, weight = FontWeight.SemiBold)
                DTxt("登录后会列出你的设备", color = c.onSurface2, size = 12.5.sp)
            }
        }
        Box(Modifier.padding(horizontal = 4.dp, vertical = 6.dp)) {
            DPrimaryButton("登录", Modifier.fillMaxWidth(), height = 40.dp) { model.openModal(LoginPickModal()) }
        }
        return
    }
    val ring = when (id.kind) { "official" -> c.srcOfficial; "server" -> c.srcServer; else -> c.srcTs }
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        DCatAvatar(40.dp, ring)
        Column(Modifier.weight(1f)) {
            DTxt(id.name, size = 15.sp, weight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Box(Modifier.padding(top = 4.dp)) { DTag(id.label, ring) }
        }
    }
    PopSep()
    PopoverItem("me", "我的账号", "已登录 ${model.identities().size}") { model.openModal(AccountModal()) }
    PopoverItem("swap", "显示哪个身份", if (model.displayKey == null) "自动" else model.shownIdentity()?.name) { model.openModal(DisplayModal()) }
    PopoverItem("route", "线路与登录") { model.popover = null; model.view = DesktopView.Servers }
    PopSep()
    PopoverItem("logout", "退出全部登录", danger = true) { model.logoutAll() }
}

@Composable
private fun MainMenu(model: DesktopModel) {
    val items = listOf(
        Triple("file", "已接收文件", "stub"),
        Triple("mail", "消息中心", "stub"),
        Triple("help", "帮助与反馈", "stub"),
        Triple("hand", "新手引导", "guide"),
        Triple("devices", "如何添加设备", "add"),
        Triple("code", "开源与许可", "licenses"),
        Triple("refresh", "检查更新", "update"),
    )
    items.forEach { (icon, label, action) ->
        PopoverItem(icon, label) {
            when (action) {
                "add" -> model.openModal(HowAddModal())
                "licenses" -> model.openModal(LicensesModal())
                "update" -> model.showToast("已是最新版本")
                "guide" -> model.replayGuides()
                else -> model.showToast("「$label」暂未开放")
            }
        }
    }
}

@Composable
private fun DeviceMenu(model: DesktopModel, deviceId: String?) {
    val d = model.device(deviceId) ?: return
    PopoverItem("refresh", "刷新") { model.showToast("设备状态已刷新") }
    PopoverItem("info", "设备详情") { model.openModal(DeviceInfoModal(d.id)) }
    PopoverItem("pencil", "重命名") { model.openModal(RenameModal(d.id, d.name)) }
    PopoverItem("trash", "删除设备", danger = true) {
        model.openModal(ConfirmModal("删除设备？", "${d.name} 会从全部设备里移除", "删除") { model.hideDevice(d.id) })
    }
}
