// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.theme.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.domain.TAILSCALE_IDENTITY
import io.github.chenming0v0.oreach.domain.MediaRole
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.draw.alpha

@Composable
fun DesktopPopoverHost(model: DesktopModel) {
    val pop = model.popover ?: return
    if (pop.kind == DesktopPopoverKind.ControlCenter) {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().pointerInput(pop) { detectTapGestures { model.popover = null } })
            ControlCenterPopover(model)
        }
        return
    }
    val anchor = model.anchors[DesktopAnchorKey(pop.kind, pop.deviceId)]?.translate(-model.surfaceOrigin) ?: return
    val c = OreachTheme.colors
    val density = LocalDensity.current
    var size by remember(pop) { mutableStateOf(IntSize.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val viewport = with(density) { IntSize(maxWidth.roundToPx(), maxHeight.roundToPx()) }
        val margin = with(density) { 8.dp.roundToPx() }
        val gap = with(density) { 6.dp.roundToPx() }
        LaunchedEffect(anchor, viewport) {
            if (anchor.bottom <= 0 || anchor.top >= viewport.height || anchor.right <= 0 || anchor.left >= viewport.width) model.popover = null
        }
        Box(Modifier.fillMaxSize().pointerInput(pop) { detectTapGestures { model.popover = null } })
        val position = desktopMenuPosition(anchor, size, viewport, gap, margin, pop.kind == DesktopPopoverKind.DeviceMenu)
        val width = if (pop.kind in listOf(DesktopPopoverKind.Menu, DesktopPopoverKind.DeviceMenu)) 200.dp else 300.dp
        Column(
            Modifier.offset { position }.width(width.coerceAtMost((maxWidth - 16.dp).coerceAtLeast(0.dp)))
                .heightIn(max = (maxHeight - 16.dp).coerceAtLeast(0.dp))
                .onSizeChanged { size = it }.alpha(if (size == IntSize.Zero) 0f else 1f)
                .prototypeEnter(kind = PrototypeEnter.Popup, sequenceKey = pop)
                .shadow(if (c.isDark) 26.dp else 16.dp, RoundedCornerShape(14.dp))
                .clip(RoundedCornerShape(14.dp)).background(c.dialog)
                .border(1.dp, c.divider, RoundedCornerShape(14.dp))
                .pointerInput(pop) { detectTapGestures { } }
                .verticalScroll(rememberScrollState()).padding(6.dp),
        ) {
            when (pop.kind) {
                DesktopPopoverKind.Screen -> ScreenMenu(model)
                DesktopPopoverKind.Notice -> NoticeMenu(model)
                DesktopPopoverKind.Account -> AccountMenu(model)
                DesktopPopoverKind.Menu -> MainMenu(model)
                DesktopPopoverKind.DeviceMenu -> DeviceMenu(model, pop.deviceId)
                DesktopPopoverKind.ControlCenter -> Unit
            }
        }
    }
}

typealias ColumnScopeLike = androidx.compose.foundation.layout.ColumnScope

@Composable
fun PopoverItem(
    icon: String,
    label: String,
    end: String? = null,
    danger: Boolean = false,
    enabled: Boolean = true,
    guideId: String? = null,
    onClick: () -> Unit,
) {
    val c = OreachTheme.colors
    DHoverBox(
        Modifier.fillMaxWidth().height(38.dp).then(if (guideId != null) Modifier.guide(guideId) else Modifier),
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
        if (desc != null) DTxt(desc, modifier = Modifier.padding(top = 4.dp, bottom = 2.dp), color = c.onSurface2, size = 12.5.sp, lineHeight = 19.375.sp)
    }
}

@Composable
private fun PopSection(text: String) {
    DTxt(text, modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 4.dp), color = OreachTheme.colors.onSurface2, size = 12.sp)
}

@Composable
private fun PopEmpty(text: String) {
    DTxt(text, modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 10.dp), color = OreachTheme.colors.onSurface2, size = 13.sp, lineHeight = 19.5.sp)
}

@Composable
private fun PopSep() {
    Box(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp).height(1.dp).background(OreachTheme.colors.divider))
}

@Composable
private fun ScreenMenu(model: DesktopModel) {
    val phones = model.visibleDevices().filter { !it.local && it.os == "android" }
    PopHead("无线副屏", LocalDesktopVirtualDisplayStatus.current ?: "等待 Windows 上报超级屏状态")
    PopEmpty("在手机上连接这台电脑，打开「显示」并选择「超级屏」。")
    Row(Modifier.fillMaxWidth().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        DTxt("移动设备", Modifier.weight(1f), size = 13.sp, color = OreachTheme.colors.onSurface2)
        DIconButton("refresh", iconSize = 16.dp, label = "刷新设备",
            onClick = if (model.snapshot.account.busy) null else ({ model.perform(UiAction.RefreshAccounts) }))
    }
    if (phones.isEmpty()) PopEmpty("暂无移动设备")
    phones.filter { it.online }.forEach { ScreenDeviceRow(model, it, true) }
    val collapsed = model.isGroupCollapsed("screen-offline")
    Row(Modifier.fillMaxWidth().height(34.dp).clickable { model.toggleGroup("screen-offline") }
        .padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        DTxt("其他设备", Modifier.weight(1f), size = 13.sp, color = OreachTheme.colors.onSurface2)
        DIcon(if (collapsed) "chev-r" else "chev-d", 15.dp, OreachTheme.colors.onSurface2)
    }
    if (!collapsed) phones.filterNot { it.online }.forEach { ScreenDeviceRow(model, it, false) }
    PopSep()
    PopoverItem("window", "布局方向", end = "暂不可用", enabled = false) {}
}

@Composable
private fun ScreenDeviceRow(model: DesktopModel, d: DesktopDevice, online: Boolean) {
    val c = OreachTheme.colors
    val media = model.snapshot.media
    val connected = media.authorization?.let {
        it.role == MediaRole.Host && it.targetDevice().trustKey in d.memberKeys
    } == true
    val status = when {
        connected && media.streamConfiguration.currentStream?.displays?.superScreenActive == true -> "超级屏使用中"
        connected -> "会话中"
        online -> "在线"
        else -> "离线"
    }
    DHoverBox(
        Modifier.fillMaxWidth().heightIn(min = 38.dp),
        shape = RoundedCornerShape(9.dp),
        enabled = false,
        onClick = null,
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DIcon("android", 18.dp, if (online) c.onSurface else c.onSurface3, 1.8f)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                DTxt(d.name, color = if (online) c.onSurface else c.onSurface3, size = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                DeviceTags(model, d)
            }
            DTxt(status, color = if (connected) c.good else c.onSurface2, size = 12.5.sp)
        }
    }
}

internal fun desktopNotices(state: UiSnapshot): List<Pair<String, String>> = listOfNotNull(
    state.account.notice?.message?.let { "me" to it },
    state.tailscale.notice?.message?.let { "route" to it },
    state.tailnetHost.notice?.message?.let { "devices" to it },
    state.media.notice?.message?.let { "cast" to it },
    state.connection.routeNotice?.message?.let { "route" to it },
    state.connection.notice?.message?.let { "devices" to it },
    state.preferenceError?.let { "gear" to it },
).plus(state.account.servers.values.mapNotNull { it.notice?.message?.let { text -> "server" to text } })
    .distinctBy { it.second }

@Composable
private fun NoticeMenu(model: DesktopModel) {
    PopHead("通知")
    val notices = desktopNotices(model.snapshot)
    notices.forEach { (icon, text) ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DIcon(icon, 18.dp, OreachTheme.colors.onSurface, 1.7f)
            DTxt(text, Modifier.weight(1f), size = 14.sp)
        }
    }
    if (notices.isEmpty()) PopEmpty("暂无新通知")
}

@Composable
private fun AccountMenu(model: DesktopModel) {
    val c = OreachTheme.colors
    val id = model.shownIdentity()
    if (id == null) {
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, top = 10.dp, end = 10.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DCatAvatar(40.dp, empty = true)
            Column {
                DTxt("未登录", size = 15.sp, weight = FontWeight.SemiBold)
                DTxt("登录后会列出你的设备", modifier = Modifier.padding(top = 4.dp), color = c.onSurface2, size = 12.5.sp)
            }
        }
        val onLogin = { model.openModal(LoginPickModal()) }
        val source = remember { MutableInteractionSource() }
        Box(
            Modifier.fillMaxWidth()
                .padding(start = 4.dp, top = 6.dp, end = 4.dp, bottom = 4.dp)
                .desktopButtonSemantics(rememberUpdatedState(true), rememberUpdatedState(onLogin))
                .prototypePress(source, true, OreachMotion.buttonScale)
                .height(40.dp)
                .clip(RoundedCornerShape(OreachRadius.button))
                .background(c.primary)
                .clickable(source, null, onClick = onLogin),
            contentAlignment = Alignment.Center,
        ) {
            DTxt("登录", color = c.onPrimary, size = 14.5.sp, weight = FontWeight.Medium)
        }
        return
    }
    val ring = when (id.kind) { "official" -> c.srcOfficial; "server" -> c.srcServer; else -> c.srcTs }
    Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        DCatAvatar(40.dp, ring)
        Column(Modifier.weight(1f)) {
            DTxt(id.name, size = 15.sp, weight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Box(Modifier.padding(top = 4.dp)) { DTag(id.label, ring) }
        }
    }
    PopSep()
    PopoverItem("me", "我的账号", "已登录 ${model.identities().size}") { model.openModal(AccountModal()) }
    PopoverItem("swap", "显示哪个身份", if (model.displayKey == null) "自动" else model.shownIdentity()?.name, guideId = GuideTargetIds.ACCOUNT_DISPLAY) { model.openModal(DisplayModal()) }
    PopoverItem("route", "线路与登录") { model.popover = null; model.view = DesktopView.Servers }
    PopSep()
    PopoverItem("logout", "退出全部登录", danger = true) { model.popover = null; model.logoutAll() }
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
            model.popover = null
            when (action) {
                "add" -> model.openModal(HowAddModal())
                "licenses" -> model.openModal(LicensesModal())
                "update" -> model.unsupported("检查更新")
                "guide" -> model.replayGuides()
                else -> model.unsupported(label)
            }
        }
    }
}

@Composable
private fun DeviceMenu(model: DesktopModel, deviceId: String?) {
    val d = model.visibleDevices().singleOrNull { it.id == deviceId && !it.local } ?: return
    val refreshing = if (d.tailnetNode) model.snapshot.tailscale.busy else model.snapshot.account.busy
    PopoverItem("refresh", "刷新", enabled = !refreshing) {
        model.popover = null
        val refresh = if (d.tailnetNode) UiAction.InitializeTailscale else UiAction.RefreshAccounts
        model.perform(refresh) { result ->
            if (result is UiResult.Unavailable || model.view != DesktopView.Device(d.id) || model.snapshot.media.retainsResources) return@perform
            val current = model.visibleDevices().singleOrNull { it.sameIdentity(d) } ?: return@perform
            model.controlTarget(current)?.let { model.perform(UiAction.Discover(it)) }
        }
    }
    PopoverItem("info", "设备详情") { model.openModal(DeviceInfoModal(d.id)) }
    PopoverItem("pencil", "重命名", enabled = d.profileId != null && d.profileId != TAILSCALE_IDENTITY) {
        model.openModal(RenameModal(d.profileId, d.did, d.name))
    }
    PopoverItem("trash", "删除设备", danger = true, enabled = model.snapshot.deviceRevocationTarget(d.id) != null) {
        model.removeDevice(d.id)
    }
}
