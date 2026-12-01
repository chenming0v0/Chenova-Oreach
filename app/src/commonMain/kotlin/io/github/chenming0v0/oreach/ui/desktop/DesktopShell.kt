// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.guide.GuideHost
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import kotlinx.coroutines.delay
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.*
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntSize
import androidx.compose.runtime.*

@Composable
fun DesktopApp(model: DesktopModel, titleDragArea: @Composable (@Composable () -> Unit) -> Unit = { it() },
    sessionContent: (@Composable () -> Unit)? = null, guideContent: (@Composable () -> Unit)? = null) {
    val c = OreachTheme.colors
    val palette = desktopPalette()
    val signed = model.identities().isNotEmpty()
    val tailscaleOnly = model.tsLoggedIn && !model.officialLoggedIn && model.servers.none { it.loggedIn }
    DisposableEffect(model) { onDispose { model.guideScenes.close() } }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            model.reloadNow()
        }
    }
    LaunchedEffect(model.toastSeq) {
        val seq = model.toastSeq
        delay(2200)
        if (model.toastSeq == seq) model.toastMessage = null
    }
    val focus = remember { FocusRequester() }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(model.view) { model.popover = null }
    CompositionLocalProvider(LocalGuideTargets provides model.guideTargets) {
        Box(Modifier.fillMaxSize().onGloballyPositioned { model.surfaceOrigin = it.positionInRoot() }.background(palette.sideBg).focusRequester(focus)
            .onPreviewKeyEvent { event ->
                if (event.key == Key.Escape && event.type == KeyEventType.KeyDown) {
                    when {
                        model.modals.isNotEmpty() -> { model.closeModal(); true }
                        model.popover != null -> { model.popover = null; true }
                        else -> false
                    }
                } else false
            }.focusable().onSizeChanged {
                if (viewport != IntSize.Zero && viewport != it) model.popover = null
                viewport = it
            }) {
            Column(Modifier.fillMaxSize()) {
                DesktopTitleBar(model, titleDragArea)
                Row(Modifier.fillMaxWidth().weight(1f)) {
                    DesktopSidebar(model)
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(topStart = 16.dp))
                            .background(palette.mainBg),
                    ) {
                        when (val v = model.view) {
                            is DesktopView.Device -> {
                                val d = model.device(v.id)
                                if (d == null || !model.visibleDevices().contains(d)) {
                                    LaunchedEffect(v.id) { model.view = DesktopView.All }
                                    AllDevicesPage(model)
                                } else DevicePage(model, d)
                            }
                            DesktopView.All -> AllDevicesPage(model)
                            DesktopView.Assist -> AssistPage(model)
                            DesktopView.Favorites -> FavoritesPage(model)
                            DesktopView.Servers -> ServersPage(model)
                            DesktopView.Settings -> SettingsPage(model)
                        }
                    }
                }
            }
            if (model.sessionOpen && model.session != null) {
                sessionContent?.invoke()
            }
            DesktopPopoverHost(model)
            DesktopModalHost(model)
            model.toastMessage?.let { message -> DToast(message) }
            if (guideContent != null) guideContent() else GuideHost(
                registry = model.guideRegistry,
                screen = model.guideScreen,
                targets = model.guideTargets,
                isPhone = false,
                signed = signed,
                tailscaleOnly = tailscaleOnly,
                enabled = model.guideScenes.available,
                controller = model.guideController,
                onScene = { model.guideScenes.apply(it) },
                onReplayFallback = {
                    model.guideScenes.close()
                    model.closeAllModals()
                    model.popover = null
                    model.view = DesktopView.All
                },
            )
        }
    }
}

@Composable
private fun DesktopTitleBar(model: DesktopModel, dragArea: @Composable (@Composable () -> Unit) -> Unit) {
    val c = OreachTheme.colors
    val id = model.shownIdentity()
    val ring = when (id?.kind) {
        "official" -> c.srcOfficial
        "server" -> c.srcServer
        "ts" -> c.srcTs
        else -> Color.Transparent
    }
    Row(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.weight(1f)) {
            dragArea {
                Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(18.dp).clip(RoundedCornerShape(5.dp))
                        .background(Brush.linearGradient(listOf(Color(0xFF3482FF), Color(0xFF8B6CFF)))))
                    DTxt("辰夕易达", size = 13.5.sp, weight = FontWeight.SemiBold)
                }
            }
        }
        Row(
            Modifier.padding(end = 0.dp).guide(GuideTargetIds.SHELL_ACTIONS),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TitleAction("screens", "手机作副屏", model, DesktopPopoverKind.Screen)
            Box {
                TitleAction("bell", "通知", model, DesktopPopoverKind.Notice)
                if (model.pendingCount() > 0) Box(Modifier.align(Alignment.TopEnd).offset(x = (-9).dp, y = 7.dp).size(7.dp).clip(CircleShape).background(c.poor))
            }
            Box(
                Modifier
                    .size(38.dp, 34.dp)
                    .desktopAnchor(model, DesktopPopoverKind.Account)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { togglePopover(model, DesktopPopoverKind.Account) },
                contentAlignment = Alignment.Center,
            ) {
                if (id != null) DCatAvatar(24.dp, ring) else DCatAvatar(24.dp, empty = true)
            }
            TitleAction("menu", "菜单", model, DesktopPopoverKind.Menu)
        }
        Box(Modifier.padding(start = 6.dp, end = 2.dp).width(1.dp).height(18.dp).background(c.divider))
        Row {
            listOf("min" to 14.dp, "max" to 13.dp, "close" to 14.dp).forEach { (icon, s) ->
                Box(Modifier.size(46.dp, 38.dp).clickable { model.perform(UiAction.Window(when (icon) {
                    "min" -> UiWindowAction.Minimize; "max" -> UiWindowAction.ToggleMaximize; else -> UiWindowAction.Close
                })) }, contentAlignment = Alignment.Center) {
                    DIcon(icon, s, c.onSurface, 1.6f)
                }
            }
        }
    }
}

@Composable
private fun TitleAction(icon: String, title: String, model: DesktopModel, kind: DesktopPopoverKind) {
    DHoverBox(
        Modifier.size(38.dp, 34.dp).desktopAnchor(model, kind),
        shape = RoundedCornerShape(10.dp),
        onClick = { togglePopover(model, kind) },
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { DIcon(icon, 20.dp, OreachTheme.colors.onSurface, 1.7f) }
    }
}

private fun togglePopover(model: DesktopModel, kind: DesktopPopoverKind, deviceId: String? = null) {
    model.popover = if (model.popover?.kind == kind) null else DesktopPopover(kind, deviceId)
}

@Composable
private fun DesktopSidebar(model: DesktopModel) {
    val c = OreachTheme.colors
    Column(Modifier.width(236.dp).fillMaxHeight().padding(start = 10.dp, end = 10.dp, top = 2.dp, bottom = 10.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            SideSection(model, "devices", "devices", "我的设备", guideId = GuideTargetIds.SHELL_DEVICES) {
                val devs = model.visibleDevices()
                devs.forEach { d -> SideDevice(model, d) }
                SideItem(
                    model, DesktopView.All, "grid", "全部设备", selected = model.view == DesktopView.All,
                )
            }
            SideSection(model, "assist", "assist", "远程协助") {
                SideItem(
                    model, DesktopView.Assist, "assist", "开始协助",
                    selected = model.view == DesktopView.Assist,
                    guideId = GuideTargetIds.SHELL_ASSIST,
                )
                SideItem(model, DesktopView.Favorites, "star", "收藏设备", selected = model.view == DesktopView.Favorites)
            }
            SideSection(model, "servers", "server", "服务器") {
                val cur = model.currentLine()
                Box {
                    SideItem(
                        model, DesktopView.Servers, "route", "线路与登录",
                        selected = model.view == DesktopView.Servers,
                        guideId = GuideTargetIds.SHELL_SERVERS,
                        end = {
                            if (cur != null) DLatency(model, cur, 12.sp)
                            else DTxt(if (model.identities().isEmpty()) "未登录" else "待选设备", color = c.onSurface2, size = 12.5.sp, maxLines = 1)
                        },
                    )
                    Box(Modifier.align(Alignment.CenterStart).padding(start = 0.dp)) {}
                }
                DHoverBox(
                    Modifier.fillMaxWidth().height(40.dp).guide(GuideTargetIds.SERVERS_ADD),
                    onClick = { model.openModal(AddServerModal()) },
                ) {
                    Row(Modifier.fillMaxSize().padding(start = 6.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(28.dp), contentAlignment = Alignment.Center) { DIcon("plus", 18.dp, c.primary, 1.8f) }
                        DTxt("添加服务器", size = 14.5.sp, maxLines = 1)
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.divider))
        SideItem(model, DesktopView.Settings, "gear", "设置", selected = model.view == DesktopView.Settings, leadNoDot = true)
    }
}

@Composable
private fun SideSection(
    model: DesktopModel,
    key: String,
    icon: String,
    label: String,
    guideId: String? = null,
    content: @Composable () -> Unit,
) {
    val c = OreachTheme.colors
    val collapsed = model.collapsedSide[key] == true
    DHoverBox(
        Modifier.fillMaxWidth().height(42.dp),
        shape = RoundedCornerShape(10.dp),
        onClick = { model.toggleSide(key) },
    ) {
        Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            DIcon(icon, 20.dp, c.primary, 1.7f)
            Spacer(Modifier.width(10.dp))
            DTxt(label, size = 14.5.sp, weight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            DIcon(if (collapsed) "chev-d" else "chev-u", 15.dp, c.onSurface2, 2f)
        }
    }
    if (!collapsed) {
        Column(
            Modifier
                .fillMaxWidth()
                .then(if (guideId != null) Modifier.guide(guideId) else Modifier)
                .padding(bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) { content() }
    }
}

@Composable
private fun SideDevice(model: DesktopModel, d: DesktopDevice) {
    val c = OreachTheme.colors
    val selected = (model.view as? DesktopView.Device)?.id == d.id
    DHoverBox(
        Modifier.fillMaxWidth().height(40.dp),
        shape = RoundedCornerShape(10.dp),
        selected = selected,
        onClick = {
            model.openDevice(d.id)
        },
    ) {
        if (selected) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .width(3.dp)
                    .height(16.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(c.primary),
            )
        }
        Row(Modifier.fillMaxSize().padding(start = 6.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(if (d.online) c.good else Color.Transparent))
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .size(20.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(if (d.os == "win" && d.online) Color(0xFF3482FF) else c.off),
                contentAlignment = Alignment.Center,
            ) {
                DIcon(when (d.os) { "win" -> "win"; "android" -> "android"; else -> "devices" }, 12.dp, Color.White, 1.8f)
            }
            Spacer(Modifier.width(8.dp))
            DTxt(
                d.name,
                modifier = Modifier.weight(1f),
                size = 14.5.sp,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                color = if (d.online) c.onSurface else c.onSurface2,
            )
            if (model.controllers(d).isNotEmpty()) {
                Row(
                    Modifier.clip(RoundedCornerShape(7.dp)).background(c.primaryWeak).padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    DIcon("cast", 11.dp, c.primary, 2f)
                    DTxt("${model.controllers(d).size}", color = c.primary, size = 10.5.sp)
                }
            }
        }
    }
}

@Composable
private fun SideItem(
    model: DesktopModel,
    target: DesktopView,
    icon: String,
    label: String,
    selected: Boolean,
    leadNoDot: Boolean = false,
    guideId: String? = null,
    end: @Composable () -> Unit = {},
) {
    val c = OreachTheme.colors
    DHoverBox(
        Modifier
            .fillMaxWidth()
            .height(40.dp)
            .then(if (guideId != null) Modifier.guide(guideId) else Modifier),
        shape = RoundedCornerShape(10.dp),
        selected = selected,
        onClick = {
            model.closeAllModals()
            model.popover = null
            model.view = target
        },
    ) {
        if (selected) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .width(3.dp)
                    .height(16.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(c.primary),
            )
        }
        Row(Modifier.fillMaxSize().padding(start = 6.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!leadNoDot) {
                Spacer(Modifier.width(6.dp))
                Spacer(Modifier.width(8.dp))
            }
            Box(Modifier.width(22.dp), contentAlignment = Alignment.Center) { DIcon(icon, 18.dp, c.primary, 1.8f) }
            Spacer(Modifier.width(8.dp))
            DTxt(label, modifier = Modifier.weight(1f), size = 14.5.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            end()
        }
    }
}
