// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.keymap.KeymapEditOverlay
import io.github.chenming0v0.oreach.ui.keymap.KeymapLayer
import io.github.chenming0v0.oreach.ui.keymap.KeymapState
import io.github.chenming0v0.oreach.ui.keymap.MouseGlyph
import io.github.chenming0v0.oreach.ui.phone.BindPhoneSessionBack
import io.github.chenming0v0.oreach.ui.theme.PrototypeEnter
import io.github.chenming0v0.oreach.ui.theme.prototypeEnter

/**
 * 手机横屏远控画面。
 *
 * 只依赖 [RemoteSessionState]、[KeymapState] 和回调，桌面端 / 手机端外壳都可以直接嵌入。
 * 计时和连接结果由宿主维护在 [RemoteSessionState.elapsedSeconds] 与 [RemoteSessionState.info] 里。
 */
@Composable
fun PhoneRemoteScreen(
    state: RemoteSessionState,
    keymap: KeymapState,
    mediaContent: @Composable (Modifier, RemoteSurfaceOptions) -> Unit,
    modifier: Modifier = Modifier,
    onToast: (String) -> Unit = {},
    guideSeen: Boolean = true,
    guideReady: Boolean = true,
    onGuideShown: () -> Unit = {},
) {
    var guideStep by remember { mutableStateOf(0) }
    var operationBounds by remember { mutableStateOf<Rect?>(null) }
    var powerConfirm by remember { mutableStateOf<Boolean?>(null) }
    val pip = state.runtime.pictureInPicture
    val input = rememberRemoteInput(state) {
        state.runtime.inputSuspended || pip || keymap.edit || guideStep != 0 || powerConfirm != null || state.exitConfirmOpen
    }
    val onExit = { input.releaseAll(); state.requestStop() }
    val onMinimize = { input.releaseAll(); state.requestMinimize() }
    val closeKeyboard = { input.releaseAll(); state.modifiers = emptyList(); state.keyboardTab = null }
    val openKeyboard = { if (input.enabled) { input.releaseAll(); state.openPhoneKeyboard() } }
    BindPhoneSessionBack {
        when {
            pip -> false
            state.exitConfirmOpen -> { state.exitConfirmOpen = false; true }
            powerConfirm != null -> { powerConfirm = null; true }
            state.stopRequested || state.runtime.stopping -> true
            guideStep != 0 -> { guideStep = 0; true }
            state.keyboardTab != null -> { closeKeyboard(); true }
            keymap.pick != null -> { keymap.enterPick(null); true }
            keymap.edit -> { keymap.cancelEdit(); true }
            state.panelOpen && state.page != RemotePanelPage.MAIN -> { state.navigate(state.backFromPage(), backward = true); true }
            state.panelOpen -> { state.closePanel(); true }
            else -> { input.releaseAll(); state.exitConfirmOpen = true; true }
        }
    }
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(state.canControl, state.minimized, focused, state.runtime.inputSuspended, pip) {
        if (state.runtime.inputSuspended || pip) {
            input.releaseAll()
            state.closePanel(); state.keyboardTab = null; state.exitConfirmOpen = false
        }
        if (!state.canControl || state.minimized || !focused || state.runtime.inputSuspended || pip) { state.rightButtonMode = false; state.modifiers = emptyList() }
    }
    val canShowGuide = guideReady && !pip && !state.minimized && !state.fullscreen &&
        !state.runtime.inputSuspended && !state.stopRequested && state.runtime.error == null && !state.runtime.stopping &&
        !state.exitConfirmOpen && powerConfirm == null
    LaunchedEffect(canShowGuide, guideSeen, state.watchOnly) {
        if (!canShowGuide) {
            guideStep = 0
        } else if (!guideSeen && !state.watchOnly && guideStep == 0 && !keymap.edit) {
            closeKeyboard()
            state.closePanel()
            guideStep = 1
        }
    }
    val keyboardOpen = state.keyboardTab != null
    var keyboardHeightPx by remember(state, keyboardOpen) { mutableIntStateOf(0) }
    val keyboardTabs = state.phoneKeyboardTabs
    LaunchedEffect(state.keyboardTab, keyboardTabs, state.canControl, state.minimized) {
        val tab = state.keyboardTab ?: return@LaunchedEffect
        if (!state.canControl || state.minimized || keyboardTabs.isEmpty()) closeKeyboard()
        else if (tab !in keyboardTabs) { input.releaseAll(); state.openPhoneKeyboard() }
    }
    val editOverlay = keymap.edit
    val barHidden = state.hideBar == HideBarMode.ALL ||
        (state.hideBar == HideBarMode.KEYMAP && keymap.on)
    val railAllowed = !pip && !state.fullscreen && !editOverlay
    val railVisible = railAllowed && !keyboardOpen && (!barHidden || state.panelOpen || guideStep != 0)
    // 保持常态工具栏的适配比例；键盘占用单独交给原生视图调整拖动和指针跟随边界。
    val railWidth = if (railAllowed && !barHidden) PhoneRailWidth else 0.dp
    val operationTarget = if (guideStep == 0) Modifier else Modifier.onGloballyPositioned { operationBounds = it.boundsInRoot() }

    Box(modifier.fillMaxSize().background(Color.Black)) {
        PhoneStage(
            state = state,
            keymap = keymap,
            guideStep = guideStep,
            modalOpen = powerConfirm != null || state.exitConfirmOpen,
            railWidth = railWidth,
            keyboardBottomInsetPx = if (keyboardOpen && !pip) keyboardHeightPx else 0,
            input = input,
            onToast = onToast,
            mediaContent = mediaContent,
            modifier = Modifier.fillMaxSize().clipToBounds(),
        )

        if (!pip) {
            when {
                state.fullscreen -> {
                    RemoteFullscreenHandle(
                        onClick = { state.toggleFullscreen() },
                        modifier = Modifier.align(Alignment.CenterEnd).then(operationTarget),
                    )
                }
                !railVisible && !keyboardOpen && !editOverlay -> {
                    RemoteFab(
                        onClick = { state.openPanel(RemotePanelPage.MAIN) },
                        modifier = Modifier.align(Alignment.TopEnd).padding(top = 22.dp, end = 14.dp),
                    )
                }
                railVisible && state.info.targetPlatform == "android" -> {
                    AndroidNavRail(
                        panelOpen = state.panelOpen,
                        keyboardOpen = keyboardOpen,
                        onOps = {
                            input.releaseAll()
                            if (state.panelOpen) state.closePanel() else state.openPanel(RemotePanelPage.MAIN)
                        },
                        onKeyboard = openKeyboard,
                        onBack = { input.chord("Esc") },
                        onHome = { input.chord("Win") },
                        onTasks = { input.chord("Win+Tab") },
                        modifier = Modifier.align(Alignment.CenterEnd),
                        opsModifier = operationTarget,
                        keyboardEnabled = input.enabled && keyboardTabs.isNotEmpty(),
                        shortcutsEnabled = input.enabled && state.actions.keyboardAvailable,
                    )
                }
                railVisible -> {
                    RemoteRail(
                        panelOpen = state.panelOpen,
                        keyboardOpen = keyboardOpen,
                        tasksOpen = false,
                        onOps = {
                            input.releaseAll()
                            if (state.panelOpen) state.closePanel() else state.openPanel(RemotePanelPage.MAIN)
                        },
                        onKeyboard = openKeyboard,
                        onShowDesktop = {
                            input.chord("Win+D")
                        },
                        onTasks = {
                            input.chord("Win+Tab")
                        },
                        modifier = Modifier.align(Alignment.CenterEnd),
                        opsModifier = operationTarget,
                        keyboardEnabled = input.enabled && keyboardTabs.isNotEmpty(),
                        shortcutsEnabled = input.enabled && state.actions.keyboardAvailable,
                    )
                }
                else -> Unit
            }

            if (state.panelOpen && !state.fullscreen) {
                Box(Modifier.fillMaxSize().padding(end = PhoneRailWidth)) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false)
                                    state.closePanel()
                                }
                            },
                    )
                    RemoteOperationPanel(
                        state = state,
                        keymap = keymap,
                        onNavigate = { state.navigate(it) },
                        onBack = { state.navigate(state.backFromPage(), backward = true) },
                        input = input,
                        onToast = onToast,
                        onMinimize = onMinimize,
                        onExit = { input.releaseAll(); state.exitConfirmOpen = true },
                        onConfirmPower = { restart -> if (state.canControl && state.actions.power != null) powerConfirm = restart },
                        onStartOperationGuide = {
                            state.closePanel()
                            if (canShowGuide) { input.releaseAll(); guideStep = 1 }
                        },
                        onOpenKeyboard = openKeyboard,
                        onEditKeymap = {
                            state.closePanel()
                            state.keyboardTab = null
                            input.releaseAll()
                            keymap.on = true
                            keymap.beginEdit()
                        },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .width(300.dp)
                            .fillMaxHeight()
                            .prototypeEnter(kind = PrototypeEnter.Rail),
                    )
                }
            }

            if (keyboardOpen) {
                val panelSize = if (state.keyboardTab == RemoteKeyboardTab.IME) Modifier.imePadding()
                    else Modifier.fillMaxHeight(0.74f).prototypeEnter(kind = PrototypeEnter.Bottom)
                PhoneKeyboardPanel(
                    state = state,
                    input = input,
                    onClose = closeKeyboard,
                    onToast = onToast,
                    // 在 imePadding 外测量，包含切换栏和系统输入法占用的完整高度。
                    modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth()
                        .onSizeChanged { keyboardHeightPx = it.height }.then(panelSize),
                )
            }

            if (!(state.panelOpen && state.page == RemotePanelPage.KEYMAP_SETTINGS)) KeymapEditOverlay(
                state = keymap,
                onToast = onToast,
                modifier = Modifier.fillMaxSize(),
            )

            if (guideStep != 0 && canShowGuide) {
                if (guideStep == 1) LaunchedEffect(Unit) { onGuideShown() }
                OperationGuide(
                    step = guideStep,
                    operationBounds = operationBounds,
                    onStep = { guideStep = it },
                    onDone = { guideStep = 0 },
                )
            }

            if (state.minimized) MinimizedPlaceholder(state, state::requestRestore, Modifier.fillMaxSize())
            if (state.stopRequested || state.runtime.stopping || state.runtime.error != null) {
                Box(Modifier.fillMaxSize().background(Color(0x88000000)).clickable { }, contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        BasicText(state.runtime.error ?: "正在结束远控…", style = TextStyle(fontFamily = OreachTheme.type.fontFamily, color = Color.White))
                        if (state.runtime.error != null) SinkBox(onClick = onExit) { BasicText("重试停止", style = TextStyle(fontFamily = OreachTheme.type.fontFamily, color = RemotePalette.blue)) }
                    }
                }
            }
            if (powerConfirm != null) {
                val restart = powerConfirm == true
                val what = if (restart) "重启" else "关机"
                OreachConfirmDialog(
                    title = "$what ${state.info.name}？",
                    description = if (restart) {
                        "远控会断开，对方重启完成后可以重新连接"
                    } else {
                        "远控会断开；关机后要等对方开机才能再连"
                    },
                    okLabel = what,
                    onCancel = { powerConfirm = null },
                    onConfirm = {
                        powerConfirm = null
                        if (state.canControl) { input.releaseAll(); state.actions.power?.invoke(restart) }
                    },
                )
            }
            RemoteExitSheet(state, onExit)
        }
    }
}

@Composable
private fun MinimizedPlaceholder(
    state: RemoteSessionState,
    onRestore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures { onRestore() }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            RemotePipCard(
                name = state.info.name,
                elapsedSeconds = state.elapsedSeconds,
                onRestore = onRestore,
            )
            Spacer(Modifier.height(14.dp))
            BasicText(
                "远控已最小化 · 点此恢复",
                style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.sp, color = Color.White.copy(alpha = 0.7f)),
            )
        }
    }
}

@Composable
private fun PhoneStage(
    state: RemoteSessionState,
    keymap: KeymapState,
    guideStep: Int,
    modalOpen: Boolean,
    railWidth: Dp,
    keyboardBottomInsetPx: Int,
    input: RemoteInputController,
    onToast: (String) -> Unit,
    mediaContent: @Composable (Modifier, RemoteSurfaceOptions) -> Unit,
    modifier: Modifier = Modifier,
) {
    var insets by remember(state) { mutableStateOf(PhoneOverlayInsets()) }
    val onInsets = remember(state) { { value: PhoneOverlayInsets -> insets = value } }
    val ready = state.runtime.active && !state.stopRequested && !state.runtime.stopping &&
        !state.runtime.ended && state.runtime.error == null
    Box(modifier) {
        RemoteDesk(
            state = state, keymap = keymap, input = input, guideStep = guideStep, modalOpen = modalOpen,
            mediaContent = mediaContent, railWidth = railWidth, onOverlayInsetsChanged = onInsets,
            keyboardBottomInsetPx = keyboardBottomInsetPx,
            ready = ready,
            modifier = Modifier.fillMaxSize(),
        )
        if (ready && !state.fullscreen && !state.runtime.pictureInPicture && state.statistics != RemoteStatistics()) {
            RemotePerformanceStats(
                state = state,
                modifier = Modifier.align(AbsoluteAlignment.TopLeft)
                    .absoluteOffset { insets.safeTopLeft }
                    .padding(26.dp).prototypeEnter(2),
                compact = true,
                withBackground = false,
            )
            // 左侧快捷热区仅使用已有黑边，画面内的触摸继续交给远端。
            val gutter = with(LocalDensity.current) { insets.leftGutterPx.toDp() }
            if (gutter > 0.dp) ZoneStrip(
                onSecondaryRightMode = { state.rightButtonMode = it && input.enabled && state.actions.rightButtonAvailable },
                onUnavailable = { onToast("快捷操作键：敬请期待") },
                modifier = Modifier.align(AbsoluteAlignment.TopLeft).width(gutter.coerceAtMost(96.dp)),
            )
        }
    }
}

@Composable
private fun RemoteDesk(
    state: RemoteSessionState,
    keymap: KeymapState,
    input: RemoteInputController,
    guideStep: Int,
    modalOpen: Boolean,
    mediaContent: @Composable (Modifier, RemoteSurfaceOptions) -> Unit,
    railWidth: Dp,
    onOverlayInsetsChanged: (PhoneOverlayInsets) -> Unit,
    keyboardBottomInsetPx: Int,
    ready: Boolean,
    modifier: Modifier = Modifier,
) {
    val captureForKeymap = state.touchMode == TouchMode.POINTER && input.enabled && keymap.on && !keymap.edit && keymap.v3d.on
    val captured = state.runtime.pointerCaptured.takeIf { state.touchMode == TouchMode.POINTER }
    val view3d = captureForKeymap && captured == true
    val halfRailPx = with(LocalDensity.current) { railWidth.roundToPx() / 2f }
    val fitCenterOffsetPx = if (LocalLayoutDirection.current == LayoutDirection.Ltr) -halfRailPx else halfRailPx
    val options = remoteSurfaceOptions(state, LocalWindowInfo.current.isWindowFocused,
        blocked = keymap.edit || guideStep != 0 || modalOpen || state.panelOpen,
        keyboardPanelOpen = state.keyboardTab != null,
        pointerOwnedByKeymap = view3d,
        pointerCaptureRequested = captureForKeymap).copy(
            fitCenterOffsetPx = fitCenterOffsetPx, onOverlayInsetsChanged = onOverlayInsetsChanged,
            keyboardBottomInsetPx = keyboardBottomInsetPx,
        ).forPresentation(state.runtime)
    Box(modifier) {
        RemoteMediaSlot(options, Modifier.fillMaxSize(), mediaContent)
        if (!state.runtime.pictureInPicture) {
            KeymapLayer(
                state = keymap, input = input,
                onFunction = { when (it) {
                    io.github.chenming0v0.oreach.ui.keymap.KeymapFunction.KEYBOARD -> if (input.enabled) {
                        input.releaseAll(); state.openPhoneKeyboard()
                    }
                    io.github.chenming0v0.oreach.ui.keymap.KeymapFunction.HIDE_KEYS -> { input.releaseAll(); keymap.toggle() }
                } },
                modifier = Modifier.fillMaxSize(), pointerCaptured = captured,
                onHaptic = state.actions.haptic,
            )
            val showMouse = state.canControl && !keymap.on && !state.panelOpen && state.keyboardTab == null && !modalOpen &&
                (if (state.touchMode == TouchMode.POINTER) state.showMouseButtons else state.virtualMouse)
            if (showMouse) Row(
                Modifier.align(Alignment.BottomEnd).padding(end = railWidth + 16.dp, bottom = 34.dp).prototypeEnter(1),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (state.actions.mouseButtonsAvailable) {
                    MouseButton("L", if (state.rightButtonMode) RemoteMouseButton.RIGHT else RemoteMouseButton.LEFT, input)
                    MouseButton("R", RemoteMouseButton.RIGHT, input)
                }
                if (state.actions.wheelAvailable) WheelCluster(input)
            }
            if (ready && state.watchOnly) Badge("仅观看 · 不会操作对方", Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 32.dp))
            if (ready && state.rightButtonMode) Badge("右键模式 · 松手恢复",
                Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 32.dp), Color(0xFF245BB3))
            if (ready && state.actions.input == null && !state.watchOnly) Badge("虚拟输入当前不可用", Modifier.align(Alignment.TopCenter).padding(top = 14.dp))
        }
    }
}

@Composable
private fun MouseButton(side: String, button: RemoteMouseButton, input: RemoteInputController) {
    val buttons = listOf(RemoteButton.Mouse(button))
    Box(Modifier.size(46.dp).background(Color(0x8C24242A), CircleShape)
        .semantics {
            role = Role.Button
            contentDescription = if (side == "L") "鼠标左键" else "鼠标右键"
            if (input.enabled) onClick { input.tap(buttons); true } else disabled()
        }
        .remotePress(input, buttons)
        .border(1.dp, Color.White.copy(alpha = 0.2f), CircleShape), contentAlignment = Alignment.Center) {
        MouseGlyph(side = side, size = 22.dp, tint = Color.White)
    }
}

@Composable
private fun WheelCluster(input: RemoteInputController) {
    Column(
        modifier = Modifier
            .width(30.dp)
            .height(65.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(Color(0x8C24242A))
            .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(15.dp))
            .padding(vertical = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SinkBox(
            onClick = { input.scroll(vertical = 120) },
            enabled = input.enabled,
            modifier = Modifier.width(28.dp).height(26.dp).semantics { contentDescription = "向上滚动" },
            shape = RoundedCornerShape(13.dp),
            color = Color.Transparent,
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Glyph("chev-u", 16.dp, Color.White, 2.4f)
            }
        }
        Box(Modifier.size(7.dp).background(RemotePalette.blue, CircleShape))
        SinkBox(
            onClick = { input.scroll(vertical = -120) },
            enabled = input.enabled,
            modifier = Modifier.width(28.dp).height(26.dp).semantics { contentDescription = "向下滚动" },
            shape = RoundedCornerShape(13.dp),
            color = Color.Transparent,
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Glyph("chev-d", 16.dp, Color.White, 2.4f)
            }
        }
    }
}

@Composable
private fun Badge(text: String, modifier: Modifier = Modifier, background: Color = Color(0x8C000000)) {
    BasicText(
        text,
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(background)
            .padding(horizontal = 12.dp, vertical = 5.dp),
        style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.sp, color = Color.White),
    )
}

/** 左侧三块热区：第一块按住时单击变右键，另外两块预留。 */
@Composable
private fun AndroidNavRail(
    panelOpen: Boolean,
    keyboardOpen: Boolean,
    onOps: () -> Unit,
    onKeyboard: () -> Unit,
    onBack: () -> Unit,
    onHome: () -> Unit,
    onTasks: () -> Unit,
    modifier: Modifier = Modifier,
    opsModifier: Modifier = Modifier,
    keyboardEnabled: Boolean = true,
    shortcutsEnabled: Boolean = true,
) {
    Column(
        modifier = modifier
            .width(PhoneRailWidth)
            .fillMaxHeight()
            .background(RemotePalette.rail)
            .drawBehind { drawRect(Color.White.copy(alpha = 0.06f), size = Size(1.dp.toPx(), size.height)) }
            .padding(vertical = 10.dp),
        verticalArrangement = Arrangement.SpaceEvenly,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AndroidRailItem("sliders", "操作", panelOpen, onOps, opsModifier)
        AndroidRailItem("keyboard", "键盘", keyboardOpen, onKeyboard, enabled = keyboardEnabled)
        AndroidRailItem("chev-l", "返回", false, onBack, enabled = shortcutsEnabled)
        AndroidRailItem("desk", "主页", false, onHome, enabled = shortcutsEnabled)
        AndroidRailItem("grid", "多任务", false, onTasks, enabled = shortcutsEnabled)
    }
}

@Composable
private fun AndroidRailItem(
    icon: String,
    label: String,
    on: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val tint = if (!enabled) Color.White.copy(alpha = .34f) else if (on) RemotePalette.blue else RemotePalette.white86
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Glyph(icon, 22.dp, tint, 1.7f)
        BasicText(
            label,
            style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 10.5.sp, color = tint),
        )
    }
}
@Composable
private fun ZoneStrip(
    onSecondaryRightMode: (Boolean) -> Unit,
    onUnavailable: () -> Unit,
    modifier: Modifier,
) {
    Column(modifier.fillMaxHeight()) {
        repeat(3) { index ->
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .pointerInput(index) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            down.consume()
                            if (index == 0) {
                                onSecondaryRightMode(true)
                            } else {
                                onUnavailable()
                            }
                            try {
                                while (true) {
                                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) break
                                    change.consume()
                                }
                            } finally { if (index == 0) onSecondaryRightMode(false) }
                        }
                    },
            )
        }
    }
}
