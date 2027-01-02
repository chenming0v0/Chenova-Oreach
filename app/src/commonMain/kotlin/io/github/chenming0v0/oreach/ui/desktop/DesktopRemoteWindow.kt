// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalWindowInfo
import io.github.chenming0v0.oreach.ui.keymap.*
import io.github.chenming0v0.oreach.ui.session.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.theme.PrototypeEnter
import io.github.chenming0v0.oreach.ui.theme.prototypeEnter

internal val LocalRemoteTitleDragArea = staticCompositionLocalOf<(@Composable (@Composable () -> Unit) -> Unit)?> { null }

/** 命中空白区，避免穿透到下层设备或媒体按钮。子控件仍正常收取事件。 */
private fun Modifier.coverBackground() = pointerInput(Unit) {
    awaitPointerEventScope { while (true) awaitPointerEvent() }
}

/** 正式桌面远控根；等待首帧、最小化和停止时保持同一媒体槽。 */
@Composable
fun RemoteWindow(
    state: RemoteSessionState,
    mediaContent: @Composable (Modifier, RemoteSurfaceOptions) -> Unit,
    modifier: Modifier = Modifier,
    windowMaximized: Boolean = false,
    onToast: (String) -> Unit = {},
    keymap: KeymapState? = null,
    connectionStatus: String? = null,
    onRetry: (() -> Unit)? = null,
) {
    val c = OreachTheme.colors
    val palette = desktopPalette()
    val runtime = state.runtime
    val stopping = state.stopRequested || runtime.stopping
    val ready = runtime.active && !stopping && !runtime.ended && runtime.error == null && connectionStatus == null
    val ui = remember(state, ready) { RemoteControlCenterState() }
    val scenes = LocalDesktopGuideScenes.current
    DisposableEffect(scenes, state, ui) {
        scenes?.attachRemote(state, ui)
        onDispose { scenes?.detachRemote(ui) }
    }
    var anchor by remember { mutableStateOf<Rect?>(null) }
    val input = rememberRemoteInput(state) { !ready || ui.expanded || scenes?.blocksRemoteInput == true }
    val stop = { input.releaseAll(); state.requestStop() }
    val minimize = { input.releaseAll(); state.requestMinimize() }
    val ms = state.statistics.roundTripMs
    val level = when { ms == null -> "off"; ms <= 60 -> "good"; ms <= 120 -> "fair"; else -> "poor" }
    val levelColor = when (level) { "good" -> c.good; "fair" -> c.fair; "poor" -> c.poor; else -> c.off }
    val options = remoteSurfaceOptions(state, LocalWindowInfo.current.isWindowFocused,
        blocked = !ready || ui.expanded || ui.keyboardOpen || keymap?.edit == true)
    Box(modifier.fillMaxSize().background(Color.Black).coverBackground().onPreviewKeyEvent { event ->
        if (!ready || !event.isCtrlPressed || !event.isAltPressed || scenes?.blocksRemoteInput == true ||
            state.minimized || keymap?.edit == true) return@onPreviewKeyEvent false
        val next = state.nextScreen()
        when {
            event.key == Key.F && state.actions.setFullscreen != null -> {
                if (event.type == KeyEventType.KeyUp) { ui.close(); state.toggleFullscreen() }
                true
            }
            event.key == Key.DirectionRight && next != null -> {
                if (event.type == KeyEventType.KeyUp) { ui.close(); state.actions.changeDisplay?.invoke(next) }
                true
            }
            else -> false
        }
    }) {
        LocalRemoteTitleDragArea.current?.invoke { Spacer(Modifier.fillMaxWidth().height(42.dp)) }
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().height(42.dp).prototypeEnter(kind = PrototypeEnter.Window).background(palette.sideBg).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f, fill = false).align(Alignment.Bottom).height(34.dp)
                        .clip(RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)).background(palette.mainBg)
                        .padding(start = 12.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DIcon(state.info.targetIcon, 16.dp, c.onSurface)
                        DTxt(state.info.name, Modifier.weight(1f, fill = false), size = 13.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        DIconButton("close", onClick = stop, size = 24.dp, iconSize = 13.dp, tint = c.onSurface2, label = "退出远控")
                    }
                    if (ready) {
                        Spacer(Modifier.width(8.dp))
                        DIconButton("plus", onClick = { onToast("新建标签暂未开放") }, size = 24.dp, iconSize = 16.dp, tint = c.onSurface2)
                        Row(Modifier.padding(start = 14.dp).guide(GuideTargetIds.SESSION_NET), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            DBars(level, levelColor)
                            DTxt(formatRemoteDuration(state.elapsedSeconds), color = c.onSurface2, size = 13.sp, maxLines = 1)
                        }
                    }
                }
                if (ready) {
                    DIconButton("mic", onClick = { onToast("语音当前不可用") }, size = 34.dp, iconSize = 18.dp)
                    Spacer(Modifier.width(6.dp))
                    Row(Modifier.height(30.dp).guide(GuideTargetIds.SESSION_CC).clip(RoundedCornerShape(9.dp)).background(c.surface)
                        .onGloballyPositioned { anchor = it.boundsInRoot() }
                        .clickable { if (ui.expanded) ui.close() else ui.expanded = true }.padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        DIcon("sliders", 17.dp, c.onSurface, 1.7f)
                        DTxt("控制中心", size = 13.sp)
                    }
                    Spacer(Modifier.width(6.dp))
                }
                Row {
                    Box(Modifier.size(44.dp, 42.dp).semantics { contentDescription = "最小化远控窗口" }
                        .clickable(enabled = state.actions.minimize != null, role = Role.Button, onClick = minimize), contentAlignment = Alignment.Center) {
                        DIcon("min", 14.dp, if (state.actions.minimize != null) c.onSurface else c.off, 1.6f)
                    }
                    Box(Modifier.size(44.dp, 42.dp).semantics {
                        contentDescription = if (windowMaximized) "还原远控窗口" else "最大化远控窗口"
                    }
                        .clickable(enabled = state.actions.maximize != null, role = Role.Button) { state.actions.maximize?.invoke() }, contentAlignment = Alignment.Center) {
                        DIcon(if (windowMaximized) "copy" else "max", 13.dp, if (state.actions.maximize != null) c.onSurface else c.off, 1.6f)
                    }
                    Box(Modifier.size(44.dp, 42.dp).semantics { contentDescription = "关闭远控窗口" }
                        .clickable(onClick = stop), contentAlignment = Alignment.Center) { DIcon("close", 14.dp, c.onSurface, 1.6f) }
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                val showSurface = ready && !ui.expanded && !ui.keyboardOpen && !state.minimized && !stopping
                val media = if (showSurface) Modifier.fillMaxSize()
                    else Modifier.size(1.dp).alpha(0f).clearAndSetSemantics { }.focusProperties { canFocus = false }
                RemoteMediaSlot(options, media, mediaContent)
                if (!ready && !stopping) {
                    DesktopConnectionPane(state.info, connectionStatus ?: runtime.error ?: "正在准备连接",
                        failed = runtime.error != null, onStop = stop, onRetry = onRetry)
                }
                if (ready && !runtime.pictureInPicture && keymap != null) {
                    KeymapLayer(
                        state = keymap,
                        input = input,
                        onFunction = { function ->
                            when (function) {
                                KeymapFunction.KEYBOARD -> {
                                    state.keyboardTab = RemoteKeyboardTab.PC
                                    ui.keyboardOpen = true
                                }
                                KeymapFunction.HIDE_KEYS -> { input.releaseAll(); keymap.toggle() }
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                        pointerCaptured = state.runtime.pointerCaptured,
                        onHaptic = state.actions.haptic,
                    )
                    KeymapEditOverlay(state = keymap, onToast = onToast, modifier = Modifier.fillMaxSize())
                }
                if (ready && state.statistics != RemoteStatistics()) {
                    RemotePerformanceStats(state, Modifier.align(Alignment.BottomEnd).guide(GuideTargetIds.SESSION_STATS).padding(end = 14.dp, bottom = 54.dp))
                }
            }
            if (ready && state.info.targetPlatform == "android") {
                Row(
                    Modifier.fillMaxWidth().height(44.dp).background(palette.sideBg),
                    horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DSecondaryButton("返回", Modifier.width(88.dp), height = 30.dp, onClick = { input.chord("Esc") })
                    DSecondaryButton("主页", Modifier.width(88.dp), height = 30.dp, onClick = { input.chord("Win") })
                    DSecondaryButton("多任务", Modifier.width(88.dp), height = 30.dp, onClick = { input.chord("Win+Tab") })
                }
            }
        }
        if (ready) RemoteControlCenter(state, ui, onClose = ui::close, onToast = onToast,
            onMinimize = minimize, onExit = stop, onFullscreen = state::toggleFullscreen,
            guideTargets = LocalGuideTargets.current, anchor = anchor,
            input = input, keymap = keymap)
        if (ready && ui.keyboardOpen) RemoteKeyboardPanel(
            state = state,
            input = input,
            onClose = { ui.keyboardOpen = false },
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().fillMaxHeight(0.62f),
        )
        if (ready && state.minimized) Box(Modifier.fillMaxSize().background(Color(0xEE000000)).clickable { state.requestRestore() }, contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                RemotePipCard(state.info.name, state.elapsedSeconds, state::requestRestore)
                DTxt("远控已最小化 · 点此恢复", color = Color.White)
            }
        }
        if (stopping) Box(
            Modifier.fillMaxSize().background(Color(0xAA000000)).clickable { }, contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                DTxt(state.runtime.error ?: "正在结束远控…", color = Color.White)
                if (state.runtime.error != null) DTxt("重试停止", Modifier.clickable(onClick = stop), color = c.primary)
            }
        }
    }
}

private val RemoteSessionInfo.targetIcon: String get() = when (targetPlatform) {
    "android" -> "android"
    "windows" -> "monitor"
    else -> "devices"
}

@Composable
private fun DesktopConnectionPane(info: RemoteSessionInfo, status: String, failed: Boolean,
    onStop: () -> Unit, onRetry: (() -> Unit)?) {
    val c = OreachTheme.colors
    val accent = if (failed) c.poor else c.primary
    val card = RoundedCornerShape(24.dp)
    BoxWithConstraints(Modifier.fillMaxSize().coverBackground().background(desktopPalette().mainBg)
        .background(Brush.radialGradient(listOf(accent.copy(alpha = 0.12f), Color.Transparent)))
        .padding(12.dp), contentAlignment = Alignment.Center) {
        val compact = maxHeight < 340.dp || maxWidth < 300.dp
        Column(Modifier.widthIn(max = 416.dp).fillMaxWidth().clip(card).background(c.surface)
            .border(1.dp, c.divider, card).verticalScroll(rememberScrollState()).padding(if (compact) 12.dp else 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (compact) DIcon(info.targetIcon, 32.dp, accent)
            else if (info.targetPlatform == "android") {
                val phone = RoundedCornerShape(10.dp)
                Box(Modifier.size(44.dp, 76.dp).background(accent.copy(alpha = 0.1f), phone)
                    .border(2.dp, accent, phone).padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                    DIcon("android", 34.dp, accent)
                    Spacer(Modifier.align(Alignment.BottomCenter).size(15.dp, 2.dp).background(accent, phone))
                }
            } else DIcon(info.targetIcon, 64.dp, accent, 1.4f)
            DTxt(info.name, Modifier.padding(top = if (compact) 4.dp else 14.dp),
                size = if (compact) 18.sp else 22.sp, weight = FontWeight.SemiBold,
                maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis, align = TextAlign.Center)
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (failed) DIcon("info", 16.dp, accent) else DSpinner(16.dp, accent)
                DTxt(if (failed) "连接失败" else "正在连接", weight = FontWeight.Medium)
            }
            DTxt(status, Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                color = c.onSurface.copy(alpha = 0.76f), align = TextAlign.Center, lineHeight = 22.sp)
            Row(Modifier.padding(top = if (compact) 12.dp else 22.dp).widthIn(max = 264.dp).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
                val retry = failed && onRetry != null
                DSecondaryButton(if (failed) "返回设备" else "取消连接",
                    if (retry) Modifier.weight(1f) else Modifier.width(144.dp), height = 42.dp, onClick = onStop)
                if (failed && onRetry != null) DPrimaryButton("重试", Modifier.weight(1f), height = 42.dp, onClick = onRetry)
            }
        }
    }
}

/** 旧外壳弹窗分支的兼容提示；正式控制中心由RemoteWindow内部持有。 */
@Deprecated("正式入口应调用RemoteWindow(state, mediaContent)，控制中心由该根持有")
@Composable
fun ControlCenterPopover(model: DesktopModel) {
    Box(Modifier.fillMaxSize().clickable { model.popover = null }, contentAlignment = Alignment.TopEnd) {
        DTxt("请在远控窗口内打开控制中心", Modifier.padding(20.dp).background(OreachTheme.colors.dialog).padding(16.dp))
    }
}
