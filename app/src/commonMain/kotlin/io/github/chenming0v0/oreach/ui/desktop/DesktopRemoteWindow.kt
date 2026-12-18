// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalWindowInfo
import io.github.chenming0v0.oreach.ui.keymap.*
import io.github.chenming0v0.oreach.ui.session.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.theme.PrototypeEnter
import io.github.chenming0v0.oreach.ui.theme.prototypeEnter

/** 正式桌面远控根；媒体槽在最小化和停止等待中保持同一组合位置。 */
@Composable
fun RemoteWindow(
    state: RemoteSessionState,
    mediaContent: @Composable (Modifier, RemoteSurfaceOptions) -> Unit,
    modifier: Modifier = Modifier,
    windowMaximized: Boolean = false,
    onToast: (String) -> Unit = {},
    keymap: KeymapState? = null,
) {
    val c = OreachTheme.colors
    val palette = desktopPalette()
    val ui = rememberRemoteControlCenterState()
    val scenes = LocalDesktopGuideScenes.current
    DisposableEffect(scenes, state, ui) {
        scenes?.attachRemote(state, ui)
        onDispose { scenes?.detachRemote(ui) }
    }
    var anchor by remember { mutableStateOf<Rect?>(null) }
    val input = rememberRemoteInput(state) { ui.expanded || scenes?.blocksRemoteInput == true }
    val stop = { input.releaseAll(); state.requestStop() }
    val minimize = { input.releaseAll(); state.requestMinimize() }
    val ms = state.statistics.roundTripMs
    val level = when { ms == null -> "off"; ms <= 60 -> "good"; ms <= 120 -> "fair"; else -> "poor" }
    val levelColor = when (level) { "good" -> c.good; "fair" -> c.fair; "poor" -> c.poor; else -> c.off }
    val options = remoteSurfaceOptions(state, LocalWindowInfo.current.isWindowFocused,
        blocked = ui.expanded || ui.keyboardOpen || keymap?.edit == true)
    Box(modifier.fillMaxSize().background(Color.Black).onPreviewKeyEvent { event ->
        if (!event.isCtrlPressed || !event.isAltPressed || scenes?.blocksRemoteInput == true ||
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
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().height(42.dp).prototypeEnter(kind = PrototypeEnter.Window).background(palette.sideBg).padding(start = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.align(Alignment.Bottom).height(34.dp).clip(RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)).background(palette.mainBg).padding(start = 12.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DIcon("shield", 15.dp, c.onSurface, 1.8f)
                    DTxt(state.info.name, size = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    DIconButton("close", onClick = stop, size = 24.dp, iconSize = 13.dp, tint = c.onSurface2, label = "退出远控")
                }
                Spacer(Modifier.width(8.dp))
                DIconButton("plus", onClick = { onToast("新建标签暂未开放") }, size = 24.dp, iconSize = 16.dp, tint = c.onSurface2)
                Row(Modifier.padding(start = 14.dp).guide(GuideTargetIds.SESSION_NET), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DBars(level, levelColor)
                    DTxt(formatRemoteDuration(state.elapsedSeconds), color = c.onSurface2, size = 13.sp)
                }
                Spacer(Modifier.weight(1f))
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
                RemoteMediaSlot(options, Modifier.fillMaxSize(), mediaContent)
                if (!state.runtime.pictureInPicture && keymap != null) {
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
                RemotePerformanceStats(state, Modifier.align(Alignment.BottomEnd).guide(GuideTargetIds.SESSION_STATS).padding(end = 14.dp, bottom = 54.dp))
            }
        }
        RemoteControlCenter(state, ui, onClose = ui::close, onToast = onToast,
            onMinimize = minimize, onExit = stop, onFullscreen = state::toggleFullscreen,
            guideTargets = LocalGuideTargets.current, anchor = anchor,
            input = input, keymap = keymap)
        if (ui.keyboardOpen) RemoteKeyboardPanel(
            state = state,
            input = input,
            onClose = { ui.keyboardOpen = false },
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().fillMaxHeight(0.62f),
        )
        if (state.minimized) Box(Modifier.fillMaxSize().background(Color(0xEE000000)).clickable { state.requestRestore() }, contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                RemotePipCard(state.info.name, state.elapsedSeconds, state::requestRestore)
                DTxt("远控已最小化 · 点此恢复", color = Color.White)
            }
        }
        if (state.stopRequested || state.runtime.stopping || state.runtime.error != null) Box(
            Modifier.fillMaxSize().background(Color(0xAA000000)).clickable { }, contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                DTxt(state.runtime.error ?: "正在结束远控…", color = Color.White)
                if (state.runtime.error != null) DTxt("重试停止", Modifier.clickable(onClick = stop), color = c.primary)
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
