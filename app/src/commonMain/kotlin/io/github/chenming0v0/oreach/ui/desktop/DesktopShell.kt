// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.guide.GuideHost
import io.github.chenming0v0.oreach.ui.guide.GuideScreen
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.theme.oreachBrandLogoPainter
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.Popup
import androidx.compose.runtime.*

@Composable
fun DesktopApp(model: DesktopModel, titleDragArea: @Composable (@Composable () -> Unit) -> Unit = { it() },
    sessionContent: (@Composable () -> Unit)? = null, guideContent: (@Composable () -> Unit)? = null,
    protectionSnapshot: UiSnapshot = model.snapshot) {
    val c = OreachTheme.colors
    val palette = desktopPalette()
    val signed = model.identities().isNotEmpty()
    val pageStates = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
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
    if (protectionSnapshot.hostProtected) {
        DesktopHostProtection(model, titleDragArea, protectionSnapshot)
        return
    }
    val focus = remember { FocusRequester() }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(model.view) { model.popover = null }
    val sessionGuide = model.guideScreen == GuideScreen.SESSION
    val focused = LocalWindowInfo.current.isWindowFocused
    CompositionLocalProvider(LocalGuideTargets provides model.guideTargets, LocalDesktopGuideScenes provides model.guideScenes) {
        Box(Modifier.fillMaxSize().onGloballyPositioned { model.surfaceOrigin = it.positionInRoot() }.background(palette.sideBg).focusRequester(focus)
            .onPreviewKeyEvent { event ->
                if (event.key == Key.Escape && event.type == KeyEventType.KeyDown) {
                    when {
                        model.guideController.skip() -> true
                        model.modals.isNotEmpty() -> { model.closeModal(); true }
                        model.popover != null -> { model.popover = null; true }
                        model.guideScenes.closeRemoteMenu() -> true
                        else -> false
                    }
                } else false
            }.focusable().onSizeChanged {
                if (viewport != IntSize.Zero && viewport != it) model.popover = null
                viewport = it
            }) {
            Column(Modifier.fillMaxSize()) {
                DesktopTitleBar(model, titleDragArea)
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val sideWidth = (maxWidth - 480.dp).coerceIn(144.dp, 236.dp)
                Row(Modifier.fillMaxSize()) {
                    DesktopSidebar(model, sideWidth)
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(topStart = 16.dp))
                            .background(palette.mainBg),
                    ) {
                        val view = model.view
                        pageStates.SaveableStateProvider(view.toString()) {
                            Box(Modifier.fillMaxSize().prototypeEnter(sequenceKey = view)) {
                            when (view) {
                                is DesktopView.Device -> {
                                    val device = model.device(view.id)
                                    if (device == null || !model.visibleDevices().contains(device)) {
                                        LaunchedEffect(view.id) { model.view = DesktopView.All }
                                    } else DevicePage(model, device)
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
                }
                }
            }
            if (model.sessionOpen && model.session != null) {
                sessionContent?.invoke()
            }
            DesktopPopoverHost(model)
            DesktopModalHost(model)
            model.toastMessage?.let { message -> Box(Modifier.align(Alignment.BottomCenter)) { DToast(message) } }
            if (guideContent != null) guideContent() else GuideHost(
                registry = model.guideRegistry,
                screen = model.guideScreen,
                targets = model.guideTargets,
                isPhone = false,
                signed = signed,
                tailscaleOnly = tailscaleOnly,
                enabled = model.guideScenes.available && if (sessionGuide) {
                    model.snapshot.streaming && model.guideScenes.remoteReady
                } else model.snapshot.account.loaded || model.snapshot.preview,
                controller = model.guideController,
                onScene = { model.guideScenes.apply(it) },
                pageKey = if (sessionGuide) model.session?.sessionId else model.view,
                canStart = !sessionGuide || focused,
                ownsScene = model.guideScenes.ownsScene,
                onKeepScene = model.guideScenes::keep,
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
                    Image(
                        painter = oreachBrandLogoPainter(),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        contentScale = ContentScale.Fit,
                    )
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
                if (desktopNotices(model.snapshot).isNotEmpty()) {
                    Box(Modifier.align(Alignment.TopEnd).offset(x = (-9).dp, y = 7.dp).size(7.dp).clip(CircleShape).background(c.poor))
                }
            }
            TitleHint("账号", model.popover == null) {
                DHoverBox(Modifier.size(38.dp, 34.dp).desktopAnchor(model, DesktopPopoverKind.Account)
                    .semantics { contentDescription = "账号" },
                    shape = RoundedCornerShape(10.dp), onClick = { togglePopover(model, DesktopPopoverKind.Account) }) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (id != null) DCatAvatar(24.dp) else DIcon("me", 20.dp, c.onSurface, 1.7f)
                    }
                }
            }
            TitleAction("menu", "菜单", model, DesktopPopoverKind.Menu)
        }
        Box(Modifier.padding(start = 6.dp, end = 2.dp).width(1.dp).height(18.dp).background(c.divider))
        Row {
            listOf(Triple("min", "最小化", 14.dp), Triple("max", "最大化或还原", 13.dp), Triple("close", "关闭窗口", 14.dp)).forEach { (icon, label, iconSize) ->
                Box(Modifier.size(46.dp, 38.dp).semantics { contentDescription = label }.clickable { model.perform(UiAction.Window(when (icon) {
                    "min" -> UiWindowAction.Minimize; "max" -> UiWindowAction.ToggleMaximize; else -> UiWindowAction.Close
                })) }, contentAlignment = Alignment.Center) {
                    DIcon(icon, iconSize, c.onSurface, 1.6f)
                }
            }
        }
    }
}

@Composable
private fun TitleAction(icon: String, title: String, model: DesktopModel, kind: DesktopPopoverKind) {
    TitleHint(title, model.popover == null) {
        DHoverBox(
            Modifier.size(38.dp, 34.dp).desktopAnchor(model, kind).semantics { contentDescription = title },
            shape = RoundedCornerShape(10.dp),
            onClick = { togglePopover(model, kind) },
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { DIcon(icon, 20.dp, OreachTheme.colors.onSurface, 1.7f) }
        }
    }
}

@Composable
private fun TitleHint(label: String, enabled: Boolean, content: @Composable () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(hovered, enabled) {
        visible = false
        if (hovered && enabled) { delay(360); visible = true }
    }
    Box(Modifier.hoverable(source)) {
        content()
        if (visible && hovered && enabled) {
            val offset = with(LocalDensity.current) { 29.dp.roundToPx() }
            Popup(alignment = Alignment.BottomCenter, offset = IntOffset(0, offset)) {
                Box(Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xF0242424)).padding(horizontal = 9.dp, vertical = 5.dp)) {
                    DTxt(label, color = Color.White, size = 12.sp)
                }
            }
        }
    }
}
private fun togglePopover(model: DesktopModel, kind: DesktopPopoverKind, deviceId: String? = null) {
    model.popover = if (model.popover?.kind == kind) null else DesktopPopover(kind, deviceId)
}

@Composable
private fun DesktopSidebar(model: DesktopModel, width: Dp) {
    val c = OreachTheme.colors
    val density = LocalDensity.current
    val positions = remember { mutableStateMapOf<DesktopView, Rect>() }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var scrollBounds by remember { mutableStateOf(Rect.Zero) }
    fun anchor(view: DesktopView): Modifier = Modifier.onGloballyPositioned {
        positions[view] = Rect(it.positionInRoot(), Size(it.size.width.toFloat(), it.size.height.toFloat()))
    }
    Box(Modifier.width(width).fillMaxHeight().onGloballyPositioned { origin = it.positionInRoot() }
        .semantics { isTraversalGroup = true; contentDescription = "导航" }) {
    Column(Modifier.fillMaxSize().padding(start = 10.dp, end = 10.dp, top = 2.dp, bottom = 10.dp)) {
        Column(Modifier.weight(1f).onGloballyPositioned {
            scrollBounds = Rect(it.positionInRoot(), Size(it.size.width.toFloat(), it.size.height.toFloat()))
        }.verticalScroll(rememberScrollState())) {
            SideSection(model, "devices", "devices", "我的设备", guideId = GuideTargetIds.SHELL_DEVICES) {
                val devs = model.visibleDevices().filterNot { it.local }
                devs.forEach { d -> SideDevice(model, d, anchor(DesktopView.Device(d.id))) }
                SideItem(
                    model, DesktopView.All, "grid", "全部设备", selected = model.view == DesktopView.All,
                    modifier = anchor(DesktopView.All),
                )
            }
            SideSection(model, "assist", "assist", "远程协助") {
                SideItem(
                    model, DesktopView.Assist, "assist", "开始协助",
                    selected = model.view == DesktopView.Assist,
                    modifier = anchor(DesktopView.Assist),
                    guideId = GuideTargetIds.SHELL_ASSIST,
                )
                SideItem(model, DesktopView.Favorites, "star", "收藏设备", selected = model.view == DesktopView.Favorites,
                    modifier = anchor(DesktopView.Favorites))
            }
            SideSection(model, "servers", "server", "服务器") {
                val cur = model.currentLine()
                val stackStatus = width < 224.dp
                Box {
                    SideItem(
                        model, DesktopView.Servers, "route", "线路与登录",
                        selected = model.view == DesktopView.Servers,
                        modifier = anchor(DesktopView.Servers),
                        leadNoDot = stackStatus,
                        guideId = GuideTargetIds.SHELL_SERVERS,
                        endBelowLabel = stackStatus,
                        end = {
                            if (cur != null) DLatency(model, cur, 12.sp)
                            else DTxt(when {
                                model.identities().isEmpty() -> "未登录"
                                model.snapshot.connection.routesBusy -> "查询中"
                                model.snapshot.connection.selectedDevice != null -> "暂无线路"
                                else -> "待选设备"
                            }, color = c.onSurface2, size = 12.5.sp, maxLines = 1)
                        },
                    )
                }
                DHoverBox(
                    Modifier.fillMaxWidth().height(40.dp),
                    onClick = { model.openModal(AddServerModal()) },
                ) {
                    Row(
                        Modifier.fillMaxSize().padding(start = if (stackStatus) 6.dp else 20.dp, end = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(22.dp), contentAlignment = Alignment.Center) { DIcon("plus", 18.dp, c.primary, 1.8f) }
                        Spacer(Modifier.width(8.dp))
                        DTxt("添加服务器", size = 14.5.sp, maxLines = 1)
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.divider))
        Spacer(Modifier.height(8.dp))
        SideItem(model, DesktopView.Settings, "gear", "设置", selected = model.view == DesktopView.Settings,
            leadNoDot = true, modifier = anchor(DesktopView.Settings))
    }
    val group = when (model.view) {
        is DesktopView.Device, DesktopView.All -> "devices"
        DesktopView.Assist, DesktopView.Favorites -> "assist"
        DesktopView.Servers -> "servers"
        DesktopView.Settings -> null
    }
    val target = positions[model.view]
    val visible = target != null && (group == null || (model.collapsedSide[group] != true &&
        target.top + with(density) { 12.dp.toPx() } >= scrollBounds.top &&
        target.bottom - with(density) { 12.dp.toPx() } <= scrollBounds.bottom))
    if (visible && target != null) {
        val y by animateDpAsState(with(density) { (target.top - origin.y).toDp() } + 12.dp,
            tween(if (LocalPrototypeMotion.current.reduced) 0 else 460, easing = androidx.compose.animation.core.CubicBezierEasing(0.7f, 0f, 0.25f, 1f)),
            label = "sidebar-selection-position")
        Box(Modifier.offset(x = 4.dp, y = y).width(3.dp)
            .height(with(density) { target.height.toDp() } - 24.dp)
            .background(c.primary, RoundedCornerShape(2.dp)))
    }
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
            DIcon(icon, 20.dp, c.onSurface, 1.7f)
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
                .padding(bottom = 6.dp)
                .then(if (guideId != null) Modifier.guide(guideId) else Modifier),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) { content() }
    }
}

@Composable
private fun SideDevice(model: DesktopModel, d: DesktopDevice, modifier: Modifier = Modifier) {
    val c = OreachTheme.colors
    val selected = (model.view as? DesktopView.Device)?.id == d.id
    val interaction = remember { MutableInteractionSource() }
    val scale = sideIconScale(interaction)
    DHoverBox(
        modifier.fillMaxWidth().height(40.dp),
        shape = RoundedCornerShape(10.dp),
        selected = selected,
        interactionSource = interaction,
        onClick = {
            model.openDevice(d.id)
        },
    ) {
        Row(Modifier.fillMaxSize().padding(start = 6.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (d.online) RouteStatusDot(active = true, size = 6.dp, tint = c.good) else Spacer(Modifier.width(6.dp))
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .size(20.dp)
                    .graphicsLayer { scaleX = scale; scaleY = scale }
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
                color = c.onSurface,
            )
            if (model.controllers(d).isNotEmpty()) {
                Row(
                    Modifier.height(18.dp).clip(RoundedCornerShape(6.dp))
                        .border(1.dp, c.primary.copy(alpha = 0.55f), RoundedCornerShape(6.dp)).padding(horizontal = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    DIcon("cast", 11.dp, c.primary, 2f)
                    DTxt("${model.controllers(d).size}", color = c.primary, size = 11.sp, weight = FontWeight.SemiBold)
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
    modifier: Modifier = Modifier,
    leadNoDot: Boolean = false,
    guideId: String? = null,
    endBelowLabel: Boolean = false,
    end: @Composable () -> Unit = {},
) {
    val c = OreachTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val scale = sideIconScale(interaction)
    DHoverBox(
        modifier
            .fillMaxWidth()
            .height(if (endBelowLabel) 48.dp else 40.dp)
            .then(if (guideId != null) Modifier.guide(guideId) else Modifier),
        shape = RoundedCornerShape(10.dp),
        selected = selected,
        interactionSource = interaction,
        onClick = {
            model.closeAllModals()
            model.popover = null
            model.view = target
        },
    ) {
        Row(Modifier.fillMaxSize().padding(start = 6.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!leadNoDot) {
                Spacer(Modifier.width(6.dp))
                Spacer(Modifier.width(8.dp))
            }
            Box(Modifier.width(22.dp).graphicsLayer { scaleX = scale; scaleY = scale }, contentAlignment = Alignment.Center) {
                DIcon(icon, if (icon == "grid") 17.dp else if (icon == "gear") 20.dp else 18.dp, c.primary, 1.8f)
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                DTxt(label, size = 14.5.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                if (endBelowLabel) end()
            }
            if (!endBelowLabel) end()
        }
    }
}

@Composable
private fun sideIconScale(source: MutableInteractionSource): Float {
    val hovered by source.collectIsHoveredAsState()
    val scale by animateFloatAsState(if (hovered && !LocalPrototypeMotion.current.reduced) 1.12f else 1f,
        tween(180, easing = OreachMotion.out), label = "sidebar-icon")
    return scale
}
