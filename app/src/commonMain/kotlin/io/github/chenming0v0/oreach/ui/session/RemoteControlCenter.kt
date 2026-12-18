// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.domain.SessionDisplays
import io.github.chenming0v0.oreach.domain.StreamConfigurationPolicy
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.guide.GuideTargets
import io.github.chenming0v0.oreach.ui.guide.guideTarget
import io.github.chenming0v0.oreach.ui.keymap.KeymapState
import io.github.chenming0v0.oreach.ui.theme.OreachColors
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.theme.PrototypeEnter
import io.github.chenming0v0.oreach.ui.theme.prototypeEnter
import kotlinx.coroutines.delay

internal val OreachColors.controlMenuSecondary: Color
    get() = onSurface2

private val OreachColors.controlMenuHover: Color
    get() = if (isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.05f)

/**
 * 桌面远控窗口的控制中心。放在窗口最上层，内部自带点击空白关闭的遮罩。
 */
@Composable
fun RemoteControlCenter(
    state: RemoteSessionState,
    ui: RemoteControlCenterState,
    onClose: () -> Unit,
    onToast: (String) -> Unit,
    onMinimize: () -> Unit,
    onExit: () -> Unit,
    onFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
    guideTargets: GuideTargets? = null,
    input: RemoteInputController? = null,
    keymap: KeymapState? = null,
    anchor: Rect? = null,
) {
    if (!ui.expanded) return
    val density = LocalDensity.current
    val mainScroll = rememberScrollState()
    val backdrop = remember { MutableInteractionSource() }
    val outsideMenus by backdrop.collectIsHoveredAsState()
    LaunchedEffect(outsideMenus, ui.section) {
        if (outsideMenus && ui.section != null) {
            delay(140)
            if (!state.keepControlSubmenuOpen) ui.section = null
        }
    }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val latestClose by rememberUpdatedState(onClose)
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) { focus.requestFocus() }
    BoxWithConstraints(modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }
        .focusRequester(focus).onPreviewKeyEvent { event ->
            if (event.key == Key.Escape && event.type == KeyEventType.KeyDown) { onClose(); true } else false
        }.focusable()) {
        Box(
            Modifier
                .fillMaxSize()
                .hoverable(backdrop)
                .pointerInput(Unit) { detectTapGestures { latestClose() } },
        )
        val mainWidth = minOf(230.dp, maxWidth)
        val buttonRight = anchor?.let { with(density) { (it.right - origin.x).toDp() } } ?: (maxWidth - 8.dp)
        val buttonBottom = anchor?.let { with(density) { (it.bottom - origin.y).toDp() } } ?: 42.dp
        val mainLeft = (buttonRight - mainWidth).coerceIn(0.dp, maxWidth - mainWidth)
        val mainTop = (buttonBottom + 6.dp).coerceIn(0.dp, (maxHeight - 42.dp).coerceAtLeast(0.dp))
        val closeAndRun: (() -> Unit) -> Unit = { action -> onClose(); action() }
        ControlMainMenu(
            state, ui, { closeAndRun(onMinimize) }, { closeAndRun(onExit) }, { closeAndRun(onFullscreen) }, guideTargets,
            Modifier.absoluteOffset(x = mainLeft, y = mainTop).width(mainWidth).heightIn(max = maxHeight - mainTop)
                .prototypeEnter(kind = PrototypeEnter.Popup).controlMenuSurface().verticalScroll(mainScroll).padding(6.dp),
        )
        ui.section?.let { section ->
            val leftSpace = (mainLeft - 2.dp).coerceAtLeast(0.dp)
            val subWidth = minOf(270.dp, if (leftSpace >= 160.dp) leftSpace else maxWidth)
            val subLeft = (mainLeft - subWidth - 2.dp).coerceAtLeast(0.dp)
            val rowTop = mainTop + (38 * section.ordinal).dp - with(density) { mainScroll.value.toDp() }
            val menuHeight = when (section) {
                ControlSection.QUALITY, ControlSection.TOOLS -> 540.dp
                else -> 290.dp
            }
            val subTop = rowTop.coerceIn(0.dp, (maxHeight - menuHeight).coerceAtLeast(0.dp))
            key(section) {
                ControlSubmenu(
                    state = state,
                    section = section,
                    ui = ui,
                    onToast = onToast,
                    input = input,
                    keymap = keymap,
                    onPick = closeAndRun,
                    modifier = Modifier.absoluteOffset(x = subLeft, y = subTop).width(subWidth).heightIn(max = maxHeight - subTop)
                        .prototypeEnter(kind = PrototypeEnter.Popup).controlMenuSurface().verticalScroll(rememberScrollState()).padding(6.dp),
                )
            }
        }
    }
}

@Composable
private fun ControlMainMenu(
    state: RemoteSessionState,
    ui: RemoteControlCenterState,
    onMinimize: () -> Unit,
    onExit: () -> Unit,
    onFullscreen: () -> Unit,
    guideTargets: GuideTargets?,
    modifier: Modifier,
) {
    val hoverAction: (ControlSection?) -> Unit = { section -> if (!state.keepControlSubmenuOpen) ui.section = section }
    Column(modifier) {
        ControlSection.entries.forEach { section ->
            val end = when (section) {
                ControlSection.ROUTE -> state.info.path.name
                ControlSection.QUALITY -> state.nextBitrateDraft?.let { "${it.bitrateKbps / 1000} Mbps" }
                    ?: state.info.nextStreamLabel ?: state.info.qualityLabel
                ControlSection.DISPLAY, ControlSection.WINDOW, ControlSection.SOUND -> null
                ControlSection.SECURITY -> null
                ControlSection.TOOLS -> null
            }
            ControlMenuRow(
                icon = section.icon,
                label = section.title,
                end = end,
                active = ui.section == section,
                hasSubmenu = true,
                onHover = { hoverAction(section) },
                guideModifier = when (section) {
                    ControlSection.ROUTE -> guideTargets?.let {
                        Modifier.guideTarget(it, GuideTargetIds.CC_ROUTE)
                    } ?: Modifier
                    ControlSection.QUALITY -> guideTargets?.let {
                        Modifier.guideTarget(it, GuideTargetIds.CC_IMAGE)
                    } ?: Modifier
                    else -> Modifier
                },
                onClick = { hoverAction(section) },
            )
        }
        ControlMenuRow(
            icon = "expand",
            label = "全屏",
            enabled = state.actions.setFullscreen != null,
            onHover = { hoverAction(null) },
            onClick = onFullscreen,
        )
        ControlMenuRow(
            icon = "min",
            label = "最小化到后台",
            enabled = state.actions.minimize != null,
            guideModifier = guideTargets?.takeIf { state.actions.minimize != null }?.let {
                Modifier.guideTarget(it, GuideTargetIds.CC_MIN)
            } ?: Modifier,
            onHover = { hoverAction(null) },
            onClick = onMinimize,
        )
        PopSeparator()
        ControlMenuRow(
            icon = "exit",
            label = "退出远控",
            danger = true,
            onHover = { hoverAction(null) },
            onClick = onExit,
        )
    }
}

@Composable
private fun Modifier.controlMenuSurface(): Modifier {
    val colors = OreachTheme.colors
    val shape = RoundedCornerShape(14.dp)
    return shadow(18.dp, shape).clip(shape).background(colors.dialog).border(1.dp, colors.divider, shape)
        .pointerInput(Unit) { detectTapGestures { } }
}

@Composable
private fun ControlMenuRow(
    icon: String,
    label: String,
    end: String? = null,
    active: Boolean = false,
    danger: Boolean = false,
    guideModifier: Modifier = Modifier,
    enabled: Boolean = true,
    hasSubmenu: Boolean = false,
    onHover: () -> Unit,
    onClick: () -> Unit,
) {
    val colors = OreachTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val latestHover by rememberUpdatedState(onHover)
    LaunchedEffect(hovered) { if (hovered) latestHover() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(if (enabled && (active || hovered)) colors.controlMenuHover else Color.Transparent)
            .then(guideModifier)
            .hoverable(interaction)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val tint = if (danger) colors.poor else if (enabled) colors.onSurface else colors.controlMenuSecondary
        Glyph(icon, 18.dp, tint, 1.7f)
        BasicText(
            label,
            modifier = Modifier.weight(1f),
            style = TextStyle(fontFamily = OreachTheme.type.fontFamily,
                fontSize = 14.sp,
                color = tint,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (end != null) {
            BasicText(
                end,
                modifier = Modifier.widthIn(max = 80.dp),
                style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.5.sp, color = colors.controlMenuSecondary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (hasSubmenu) Glyph("chev-r", 14.dp, colors.onSurface2, 2f)
    }
}

@Composable
private fun ControlSubmenu(
    state: RemoteSessionState,
    section: ControlSection,
    ui: RemoteControlCenterState,
    onToast: (String) -> Unit,
    input: RemoteInputController?,
    keymap: KeymapState?,
    onPick: (() -> Unit) -> Unit,
    modifier: Modifier,
) {
    Column(modifier) {
        when (section) {
            ControlSection.ROUTE -> RouteSubmenu(state, onToast, onPick)
            ControlSection.QUALITY -> QualitySubmenu(state, onToast, onPick)
            ControlSection.DISPLAY -> DisplaySubmenu(state)
            ControlSection.WINDOW -> WindowSubmenu(state, onPick)
            ControlSection.SOUND -> SoundSubmenu(state)
            ControlSection.SECURITY -> SecuritySubmenu(state)
            ControlSection.TOOLS -> ToolsSubmenu(
                state = state,
                ui = ui,
                onToast = onToast,
                input = input,
                keymap = keymap,
                onPick = onPick,
            )
        }
    }
}

@Composable
private fun RouteSubmenu(state: RemoteSessionState, onToast: (String) -> Unit, onPick: (() -> Unit) -> Unit) {
    val lines = state.info.lines
    val muted = OreachTheme.colors.controlMenuSecondary
    if (lines.isEmpty()) {
        BasicText(
            "这次经 ${state.info.path.name}（${state.info.path.label}）连接，暂无可选线路",
            modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 10.dp),
            style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.sp, lineHeight = 20.sp, color = muted),
        )
        return
    }
    BasicText(
        "当前${state.info.path.label}，选择用于下次连接，当前线路保持不变",
        modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 4.dp),
        style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.sp, color = muted),
    )
    lines.forEach { line ->
        PopCheckRow(
            label = line.name,
            end = line.measurementText,
            sub = listOf(line.source.label, state.info.routeMarks(line), line.sub).filter(String::isNotBlank).distinct().joinToString(" · "),
            checked = state.info.lineId == line.id,
            enabled = line.ok && !line.offline && state.actions.selectNextLine != null,
        ) {
            onPick { state.switchLine(line)?.let(onToast) }
        }
    }
}

@Composable
private fun QualitySubmenu(state: RemoteSessionState, onToast: (String) -> Unit, onPick: (() -> Unit) -> Unit) {
    if (state.info.streamConfiguration != null) { NextQualitySubmenu(state, onToast, onPick); return }
    val presets = listOf("自动（高清）", "原画", "超清", "高清")
    val custom = state.info.qualityMode == RemoteQualityMode.CUSTOM
    presets.forEach { quality ->
        PopCheckRow(
            label = quality,
            checked = !custom && state.info.quality == quality,
            onClick = { onPick { state.setQuality(quality) } }, enabled = state.actions.setQuality != null,
        )
    }
    PopCheckRow(
        label = "自定义码率",
        end = state.info.bitrateMbps?.let { "$it Mbps" } ?: "未提供配置",
        checked = custom,
        onClick = { state.setBitrate(state.info.bitrateMbps ?: 2) }, enabled = state.actions.setBitrate != null,
    )
    Box(Modifier.padding(start = 36.dp, end = 10.dp, bottom = 10.dp)) {
        RemoteSessionSlider(
            value = remoteBitratePosition((state.info.bitrateMbps ?: 2).toFloat()),
            onValueChange = { state.setBitrate(remoteBitrateFromPosition(it)) },
            modifier = Modifier.fillMaxWidth(),
            valueRange = 0f..100f, enabled = state.actions.setBitrate != null,
            label = "码率",
            valueLabel = state.info.bitrateMbps?.let { "$it Mbps" },
            adjustWithKey = { direction -> remoteBitratePosition((state.info.bitrateMbps ?: 2).toFloat() + direction) },
        )
    }
    PopSeparator()
    StreamConfigurationPolicy.framesPerSecond.asReversed().forEach { fps ->
        PopCheckRow(
            label = "$fps 帧",
            checked = state.info.fps == fps,
            onClick = { onPick { state.setFps(fps) } }, enabled = state.actions.setFps != null,
        )
    }
}

@Composable
private fun NextQualitySubmenu(state: RemoteSessionState, onToast: (String) -> Unit, onPick: (() -> Unit) -> Unit) {
    val config = state.info.streamConfiguration ?: return
    val available = state.actions.saveNextStream != null
    val colors = OreachTheme.colors
    val muted = colors.controlMenuSecondary
    val editingBitrate = state.nextBitrateDraft != null
    val next = state.nextBitrateDraft ?: config.nextPreference
    remoteNextQualityChoices(config, available).forEach { quality ->
        PopCheckRow(label = quality.value, checked = next.qualityPreset == quality.value,
            end = if (quality.enabled) null else "不可用", enabled = quality.enabled, locked = editingBitrate,
            onClick = { onPick { state.saveNextQuality(quality.value) } })
    }
    Box(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp)) {
        NextStreamBitrate(state, muted, inControlCenter = true, onRejected = onToast)
    }
    PopSeparator()
    remoteNextFpsChoices(config, available).asReversed().forEach { fps ->
        PopCheckRow(label = "${fps.value} 帧", checked = next.fps == fps.value,
            end = if (fps.enabled) null else "未确认", enabled = fps.enabled, locked = editingBitrate,
            onClick = { onPick { state.saveNextFps(fps.value) } })
    }
    CurrentStreamControls(state, colors.onSurface, muted)
}

@Composable
private fun DisplaySubmenu(state: RemoteSessionState) {
    val config = state.info.streamConfiguration
    val screens = config?.currentStream?.displays
    if (screens == null) {
        PopCheckRow(state.info.display?.name ?: "暂无可切换的显示屏", false, enabled = false) {}
        return
    }
    val change = state.actions.changeDisplay.takeIf { config.currentChange?.pending != true }
    screens.displays.forEachIndexed { index, screen ->
        PopCheckRow("显示屏 ${index + 1} · ${screen.name}", screens.selectedId == screen.id,
            enabled = change != null) { change?.invoke(screen.id) }
    }
    if (screens.superScreenAvailable) {
        PopCheckRow("超级屏", screens.selectedId == SessionDisplays.SuperScreenId,
            enabled = change != null) { change?.invoke(SessionDisplays.SuperScreenId) }
    }
    currentStreamLabel(config)?.let { PopCheckRow(it, false, enabled = false) {} }
}

@Composable
private fun WindowSubmenu(state: RemoteSessionState, onPick: (() -> Unit) -> Unit) {
    listOf("自适应", "实际大小 1:1", "小窗模式").forEach { mode ->
        PopCheckRow(
            label = mode,
            checked = state.info.viewMode == mode,
            onClick = { onPick { if (mode == "小窗模式") state.requestPip() else state.setViewMode(mode) } },
            enabled = if (mode == "小窗模式") state.actions.enterPip != null else state.actions.setViewMode != null,
        )
    }
    PopSeparator()
    StatsOpacityControl(state, inControlCenter = true)
}

@Composable
private fun SoundSubmenu(state: RemoteSessionState) {
    val colors = OreachTheme.colors
    val available = state.actions.setVolume != null
    if (!available) BasicText("音量：当前平台不可用", Modifier.padding(6.dp),
        style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.sp, color = colors.controlMenuSecondary))
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Glyph("volume", 16.dp, colors.onSurface, 1.7f)
        BasicText("音量", style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 14.sp, color = colors.onSurface))
        RemoteSessionSlider(
            value = state.volume,
            onValueChange = { state.setVolume(it.toInt()) }, enabled = available,
            modifier = Modifier.weight(1f),
            label = "音量",
            valueLabel = state.runtime.volumePercent?.let { "$it%" },
            adjustWithKey = { direction -> state.volume + direction },
        )
        BasicText(
            state.runtime.volumePercent?.let { "$it%" } ?: "未提供",
            style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.5.sp, color = colors.controlMenuSecondary),
        )
    }
}

@Composable
private fun SecuritySubmenu(state: RemoteSessionState) {
    RemotePref.entries.forEach { pref ->
        PopCheckRow(
            label = pref.label,
            checked = state.prefs[pref] ?: false,
            sub = "当前不可用",
            onClick = { state.togglePref(pref) }, enabled = false,
        )
    }
}

@Composable
private fun ToolsSubmenu(
    state: RemoteSessionState,
    ui: RemoteControlCenterState,
    onToast: (String) -> Unit,
    input: RemoteInputController?,
    keymap: KeymapState?,
    onPick: (() -> Unit) -> Unit,
) {
    PopIconRow(icon = "folder", label = "文件传输", enabled = false, onClick = {})
    PopIconRow(icon = "play", label = if (state.watchOnly) "恢复控制" else "启用观看模式",
        enabled = state.actions.setInputEnabled != null, onClick = { onPick(state::toggleWatch) })
    PopSeparator()
    PopCheckRow(
        label = "相对鼠标",
        checked = state.relativeMouse,
        end = "抓取指针并隐藏本地光标",
        enabled = state.canControl,
        onClick = {
            input?.releaseAll()
            state.relativeMouse = !state.relativeMouse
            onToast(if (state.relativeMouse) "相对鼠标已开启；再次点击或退出控制恢复绝对鼠标" else "已恢复绝对鼠标")
        },
    )
    PopCheckRow(
        label = "文本输入（输入法）",
        checked = state.textMode,
        end = "IME 上屏走 UTF-8",
        enabled = state.canControl,
        onClick = {
            input?.releaseAll()
            state.textMode = !state.textMode
            onToast(if (state.textMode) "文本模式已开启；普通按键改由输入法提交" else "已恢复逐键发送")
        },
    )
    PopCheckRow(
        label = "系统快捷键",
        checked = state.systemKeys,
        end = "Win / Alt+Tab / Alt+F4",
        enabled = state.canControl,
        onClick = {
            input?.releaseAll()
            state.systemKeys = !state.systemKeys
            onToast(if (state.systemKeys) "系统快捷键抓取已开启；Ctrl+Alt+Del 仍由本机处理" else "系统快捷键已交回本机")
        },
    )
    PopCheckRow(
        label = "屏幕键盘",
        checked = ui.keyboardOpen,
        end = "自绘键盘 / 输入法 / 快捷键",
        onClick = {
            ui.keyboardOpen = !ui.keyboardOpen
            if (ui.keyboardOpen) { state.keyboardTab = RemoteKeyboardTab.PC; ui.expanded = false } else input?.releaseAll()
        },
    )
    if (keymap != null) {
        PopCheckRow(
            label = "按键映射",
            checked = keymap.on,
            enabled = state.canControl,
            onClick = {
                input?.releaseAll()
                keymap.on = !keymap.on
            },
        )
        PopCheckRow(
            label = "自定义键位",
            checked = keymap.edit,
            enabled = state.canControl,
            onClick = {
                input?.releaseAll()
                keymap.on = true
                keymap.beginEdit()
            },
        )
    }
}

@Composable
private fun PopCheckRow(
    label: String,
    checked: Boolean,
    end: String? = null,
    sub: String? = null,
    enabled: Boolean = true,
    locked: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = OreachTheme.colors
    val actionable = enabled && !locked
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (sub != null) 52.dp else 38.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(if (hovered && actionable) colors.controlMenuHover else Color.Transparent)
            .hoverable(interaction, actionable)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = actionable,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.width(16.dp), contentAlignment = Alignment.CenterStart) {
            if (checked) Glyph("check", 16.dp, RemotePalette.blue, 2.2f)
        }
        Column(Modifier.weight(1f)) {
            BasicText(
                label,
                style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 14.sp, color = if (actionable) colors.onSurface else colors.controlMenuSecondary),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            sub?.let { BasicText(it, style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 11.sp, color = colors.controlMenuSecondary), maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
        end?.let {
            BasicText(it, Modifier.widthIn(max = 86.dp), style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.sp, color = colors.controlMenuSecondary),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun PopIconRow(icon: String, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = OreachTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(9.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Glyph(icon, 18.dp, if (enabled) colors.onSurface else colors.onSurface2, 1.7f)
        BasicText(label, style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 14.sp, color = if (enabled) colors.onSurface else colors.onSurface3))
    }
}

@Composable
private fun PopSeparator() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 6.dp)
            .height(1.dp)
            .background(OreachTheme.colors.divider),
    )
}
