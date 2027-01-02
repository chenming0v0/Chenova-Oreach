// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.domain.StreamConfigurationPolicy
import io.github.chenming0v0.oreach.domain.SessionDisplays
import io.github.chenming0v0.oreach.ui.theme.PrototypeEnter
import io.github.chenming0v0.oreach.ui.theme.prototypeEnter
import io.github.chenming0v0.oreach.ui.keymap.KeymapPanelRows
import io.github.chenming0v0.oreach.ui.keymap.KeymapSettingsPage
import io.github.chenming0v0.oreach.ui.keymap.KeymapState
import io.github.chenming0v0.oreach.ui.keymap.ToggleRow
import kotlin.math.pow
import kotlin.math.roundToInt

@Composable
fun RemoteOperationPanel(
    state: RemoteSessionState,
    keymap: KeymapState,
    onNavigate: (RemotePanelPage) -> Unit,
    onBack: () -> Unit,
    input: RemoteInputController,
    onToast: (String) -> Unit,
    onMinimize: () -> Unit,
    onExit: () -> Unit,
    onConfirmPower: (restart: Boolean) -> Unit,
    onStartOperationGuide: () -> Unit,
    onOpenKeyboard: () -> Unit,
    onEditKeymap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pageMotion = Modifier.prototypeEnter(kind = if (state.panelBackwards) PrototypeEnter.Back else PrototypeEnter.Push, sequenceKey = state.page)
    val topInset = when (state.page) {
        RemotePanelPage.MAIN -> 12.dp
        RemotePanelPage.PERIPH, RemotePanelPage.MORE, RemotePanelPage.PIP, RemotePanelPage.SYS -> 10.dp
        else -> 0.dp
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(RemotePalette.panel)
            .drawBehind {
                drawRect(Color.White.copy(alpha = 0.07f), size = Size(1.dp.toPx(), size.height))
            },
    ) {
        state.notice?.let { BasicText(it, Modifier.padding(8.dp), style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.sp, color = RemotePalette.orange)) }
        if (state.page != RemotePanelPage.MAIN) {
            Box(Modifier.fillMaxWidth().height(46.dp)) {
                SinkBox(
                    onClick = onBack,
                    modifier = Modifier.align(Alignment.CenterStart).padding(start = 6.dp).size(32.dp)
                        .semantics { contentDescription = "返回" },
                    shape = RoundedCornerShape(10.dp),
                    color = Color.Transparent,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Glyph("chev-l", 22.dp, Color.White, 2f)
                    }
                }
                BasicText(
                    state.page.title,
                    modifier = Modifier.align(Alignment.Center),
                    style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White),
                )
            }
        }
        if (state.page == RemotePanelPage.KEYMAP_SETTINGS) {
            KeymapSettingsPage(
                state = keymap,
                modifier = Modifier.weight(1f).fillMaxWidth().then(pageMotion),
                hapticsAvailable = state.actions.haptic != null,
            )
            return@Column
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .then(pageMotion)
                .verticalScroll(androidx.compose.runtime.key(state.page) { rememberScrollState() })
                .padding(start = 12.dp, end = 12.dp, top = topInset, bottom = 18.dp),
        ) {
            when (state.page) {
                RemotePanelPage.MAIN -> MainPage(
                    state = state,
                    keymap = keymap,
                    onNavigate = onNavigate,
                    input = input,
                    onToast = onToast,
                    onMinimize = onMinimize,
                    onExit = onExit,
                    onEditKeymap = onEditKeymap,
                )
                RemotePanelPage.LINE -> LinePage(state = state, onToast = onToast)
                RemotePanelPage.DISPLAY -> DisplayPage(state = state)
                RemotePanelPage.PERIPH -> PeripheralPage(state, input.enabled && state.phoneKeyboardTabs.isNotEmpty(), onOpenKeyboard)
                RemotePanelPage.MORE -> MorePage(
                    state = state,
                    onNavigate = onNavigate,
                    onToast = onToast,
                    onStartOperationGuide = onStartOperationGuide,
                )
                RemotePanelPage.PIP -> PipPage(state = state)
                RemotePanelPage.HIDE_BAR -> HideBarPage(state = state)
                RemotePanelPage.SYS -> SystemPage(
                    state = state,
                    input = input,
                    onConfirmPower = onConfirmPower,
                )
                RemotePanelPage.KEYMAP_SETTINGS -> Unit
            }
        }
    }
}

@Composable
private fun MainPage(
    state: RemoteSessionState,
    keymap: KeymapState,
    onNavigate: (RemotePanelPage) -> Unit,
    input: RemoteInputController,
    onToast: (String) -> Unit,
    onMinimize: () -> Unit,
    onExit: () -> Unit,
    onEditKeymap: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(bottom = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        QuickTile("exit", "退出远控") { onExit() }
        QuickTile("rotate", "旋转屏幕", enabled = false) {}
        QuickTile("volume", "声音", state.soundOn, enabled = state.actions.setVolume != null) { state.toggleSound() }
        QuickTile("eye", "仅观看", state.watchOnly, enabled = state.actions.setInputEnabled != null) { input.releaseAll(); state.toggleWatch() }
        if (state.micInQuickBar) {
            QuickTile("mic", "麦克风", state.micOn, enabled = false) { state.toggleMic() }
        }
        if (state.pipInQuickBar) {
            QuickTile("pip", "小窗模式", enabled = state.actions.enterPip != null) { input.releaseAll(); state.requestPip() }
        }
        QuickTile("expand", "全屏窗口", state.fullscreen, enabled = state.actions.setFullscreen != null) { state.toggleFullscreen() }
    }

    Spacer(Modifier.height(12.dp))
    val path = state.info.path
    SinkBox(
        onClick = { onNavigate(RemotePanelPage.LINE) },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = Color.White.copy(alpha = 0.08f),
        pressedScale = 0.97f,
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SourceSquare(sourceColor(path.source), size = 26.dp, iconSize = 15.dp)
            Column(Modifier.weight(1f)) {
                BasicText(
                    path.name,
                    style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 14.sp, lineHeight = 18.2.sp, color = Color.White),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                BasicText(
                    path.operationSubtitle,
                    modifier = Modifier.padding(top = 2.dp),
                    style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 11.5.sp, lineHeight = 17.25.sp, color = Color.White.copy(alpha = 0.55f)),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            LatencyInline(state.statistics.roundTripMs)
            Glyph("chev-r", 16.dp, Color.White.copy(alpha = 0.4f), 2f)
        }
    }

    RemoteSectionTitle("操作")
    PanelCard {
        KeymapPanelRows(
            state = keymap,
            onEdit = onEditKeymap,
            onSettings = { onNavigate(RemotePanelPage.KEYMAP_SETTINGS) },
            onToggle = {
                keymap.toggle()
                val hide = keymap.on && state.hideBar != HideBarMode.NEVER
                if (hide) state.closePanel()
                onToast(if (keymap.on) "已启用按键映射 · ${keymap.name}${if (hide) "，工具条收在右上角" else ""}" else "已关闭按键映射")
            },
        )
    }
    Spacer(Modifier.height(10.dp))
    PanelCard {
        Column {
            Box(Modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 2.dp)) {
                OreachSegmented(
                    options = listOf(SegmentOption("屏幕触控"), SegmentOption("鼠标指针")),
                    selectedIndex = if (state.touchMode == TouchMode.TOUCH) 0 else 1,
                    enabled = state.actions.touchModeAvailable,
                    onSelect = {
                        state.selectTouchMode(if (it == 0) TouchMode.TOUCH else TouchMode.POINTER)
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (state.touchMode == TouchMode.POINTER) {
                ToggleRow(
                    label = "显示鼠标按键",
                    checked = state.showMouseButtons,
                    onChange = { state.showMouseButtons = it },
                )
            } else {
                if (state.actions.tabletModeAvailable) {
                    ToggleRow(
                        label = "平板触控模式",
                        desc = "支持多点触控，玩触屏版游戏时建议开启",
                        checked = state.tabletMode,
                        onChange = { state.tabletMode = it },
                    )
                    OreachDivider()
                }
                ToggleRow(
                    label = "虚拟鼠标",
                    checked = state.virtualMouse,
                    onChange = { state.virtualMouse = it },
                )
            }
        }
    }
    Spacer(Modifier.height(10.dp))
    PanelCard {
        Column {
            RemoteValueRow("monitor", "显示", onClick = { onNavigate(RemotePanelPage.DISPLAY) })
            OreachDivider()
            RemoteValueRow("plug", "外设", onClick = { onNavigate(RemotePanelPage.PERIPH) })
            OreachDivider()
            RemoteValueRow("apps", "更多", onClick = { onNavigate(RemotePanelPage.MORE) })
        }
    }
    Spacer(Modifier.height(10.dp))
    PanelCard {
        RemoteValueRow("win", "系统快捷操作", onClick = { onNavigate(RemotePanelPage.SYS) })
    }
}

@Composable
private fun QuickTile(
    icon: String,
    label: String,
    on: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(
        if (on) RemotePalette.blue else if (pressed) Color.White.copy(alpha = 0.2f) else Color.White.copy(alpha = 0.1f),
        spring(stiffness = 900f),
        label = "quick-tile",
    )
    Column(
        modifier = Modifier
            .size(64.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        val ink = if (enabled) Color.White else Color.White.copy(alpha = 0.55f)
        Glyph(icon, 24.dp, ink, 1.8f)
        Spacer(Modifier.height(5.dp))
        BasicText(label, style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 11.sp, color = ink), maxLines = 1)
    }
}

@Composable
private fun LinePage(state: RemoteSessionState, onToast: (String) -> Unit) {
    val path = state.info.path
    if (state.actions.selectNextLine == null) CapabilityHint("线路设置")
    BasicText(
        if (state.info.lines.isEmpty()) "现在经 ${path.name}（${path.label}）连接，暂无可选线路。"
        else "现在经 ${path.name}（${path.label}）连接；选线仅用于下次连接。",
        modifier = Modifier.padding(start = 6.dp, end = 6.dp, bottom = 10.dp),
        style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.sp, lineHeight = 19.sp, color = Color.White.copy(alpha = 0.55f)),
    )
    if (state.info.lines.isEmpty()) return
    PanelCard {
        Column {
            state.info.lines.forEachIndexed { index, line ->
                if (index > 0) OreachDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 50.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            enabled = line.ok && !line.offline && state.actions.selectNextLine != null,
                        ) {
                            val message = state.switchLine(line)
                            if (message != null) onToast(message)
                        }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SourceSquare(sourceColor(line.source), size = 26.dp, iconSize = 15.dp)
                    Column(Modifier.weight(1f)) {
                        BasicText(
                            line.name,
                            style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 14.sp, color = Color.White),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val description = listOf(line.sub, state.info.routeMarks(line)).filter { it.isNotBlank() }.joinToString(" · ")
                        if (description.isNotEmpty()) {
                            BasicText(
                                description,
                                style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 11.5.sp, color = Color.White.copy(alpha = 0.55f)),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    BasicText(line.measurementText, style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 10.sp, color = RemotePalette.white55))
                    if (state.info.lineId == line.id) {
                        Glyph("check", 18.dp, RemotePalette.blue, 2.4f)
                    }
                }
            }
        }
    }
}

@Composable
private fun DisplayPage(state: RemoteSessionState) {
    val config = state.info.streamConfiguration
    PanelCard(Modifier.padding(top = 10.dp)) { StatsOpacityControl(state, inControlCenter = false) }
    if (config != null) PhoneNextStreamControls(state) else LegacyStreamControls(state)
    RemoteSectionTitle("多显示屏")
    PanelCard {
        Column {
            val displays = config?.currentStream?.displays
            if (displays == null) Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(18.dp)
                        .background(Color.White, CircleShape)
                        .border(5.dp, RemotePalette.blue, CircleShape),
                )
                Spacer(Modifier.width(12.dp))
                BasicText(state.info.display?.let { it.name + if (it.virtual) "（虚拟显示屏）" else "" }
                    ?: "正在读取显示屏信息", style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 14.sp, color = Color.White))
            } else {
                val changeDisplay = state.actions.changeDisplay.takeIf { config.currentChange?.pending != true }
                displays.displays.forEachIndexed { index, display ->
                    if (index > 0) OreachDivider()
                    DisplayChoice("显示屏 ${index + 1} · ${display.name}", display.id, displays.selectedId, changeDisplay)
                }
                if (displays.superScreenAvailable) {
                    if (displays.displays.isNotEmpty()) OreachDivider()
                    DisplayChoice("超级屏", SessionDisplays.SuperScreenId, displays.selectedId, changeDisplay)
                }
            }
            OreachDivider()
            val screen = displays?.active?.let { "${it.width} × ${it.height}" }
                ?: state.info.display?.let { "${it.width} × ${it.height}" }
            val received = state.statistics.resolution
            val resolution = when {
                received == null -> screen?.let { "被控端 $it，等待画面" } ?: "正在读取"
                received == screen -> "跟随被控端（$screen）"
                screen != null -> "$received（被控端 $screen）"
                else -> received
            }
            RemoteValueRow(null, "分辨率", resolution, enabled = false)
            OreachDivider()
            RemoteValueRow(null, "系统缩放", state.info.display?.let { "${it.scalePercent}%" } ?: "读取中", enabled = false)
            OreachDivider()
            RemoteValueRow(null, "画面缩放", state.displayMode.label,
                enabled = state.actions.displayOptionsAvailable, onClick = {
                    val modes = RemoteDisplayMode.entries
                    state.displayMode = modes[(modes.indexOf(state.displayMode) + 1) % modes.size]
                })
        }
    }
    Spacer(Modifier.height(10.dp))
    PanelCard {
        ToggleRow(
            icon = "pip",
            label = "自适应防遮挡",
            desc = "开启后画面会避开摄像头挖孔等遮挡区域",
            checked = state.notchAdaptive,
            onChange = { state.notchAdaptive = it }, enabled = state.actions.displayOptionsAvailable,
        )
    }
}

@Composable
private fun DisplayChoice(label: String, id: String, selected: String, change: ((String) -> Unit)?) {
    val isSelected = id == selected
    RemoteValueRow(null, label, if (isSelected) "当前" else null,
        onClick = change?.takeUnless { isSelected }?.let { select -> { select(id) } },
        enabled = isSelected || change != null)
}

@Composable
private fun LegacyStreamControls(state: RemoteSessionState) {
    RemoteSectionTitle("帧率与画面 · 配置值")
    if (state.actions.setFps == null) CapabilityHint("帧率")
    if (state.actions.setQuality == null) CapabilityHint("画质")
    if (state.actions.setBitrate == null) CapabilityHint("码率")
    OreachSegmented(
        options = StreamConfigurationPolicy.framesPerSecond.map { SegmentOption("$it 帧") },
        selectedIndex = state.info.fps?.let { StreamConfigurationPolicy.framesPerSecond.indexOf(it) } ?: -1,
        enabled = state.actions.setFps != null,
        onSelect = { state.setFps(StreamConfigurationPolicy.framesPerSecond[it]) },
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(10.dp))
    OreachSegmented(
        options = listOf(SegmentOption("预设画质"), SegmentOption("自定义码率")),
        selectedIndex = if (state.qualityEditor == RemoteQualityMode.PRESET) 0 else 1,
        onSelect = {
            state.setQualityMode(if (it == 0) RemoteQualityMode.PRESET else RemoteQualityMode.CUSTOM)
        },
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(10.dp))
    if (state.qualityEditor == RemoteQualityMode.PRESET) {
        OreachSegmented(
            options = listOf(
                SegmentOption("自动"),
                SegmentOption("高清", "8M"),
                SegmentOption("超清", "14M"),
                SegmentOption("原画", "30M"),
            ),
            selectedIndex = state.info.quality?.let { listOf("自动", "高清", "超清", "原画").indexOf(it) } ?: -1,
            enabled = state.actions.setQuality != null,
            onSelect = { state.setQuality(listOf("自动", "高清", "超清", "原画")[it]) },
            modifier = Modifier.fillMaxWidth(),
            tall = true,
        )
    } else {
        PanelCard {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BasicText("视频目标码率", modifier = Modifier.weight(1f), style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 14.sp, color = Color.White))
                    BasicText(
                        state.info.bitrateMbps?.let { "$it Mbps（配置）" } ?: "配置未提供",
                        style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.5.sp, color = Color.White.copy(alpha = 0.55f)),
                    )
                }
                OreachSlider(
                    value = remoteBitratePosition((state.info.bitrateMbps ?: 2).toFloat()),
                    onValueChange = { state.setBitrate(remoteBitrateFromPosition(it)) },
                    modifier = Modifier.fillMaxWidth(),
                    valueRange = 0f..100f,
                    enabled = state.actions.setBitrate != null,
                    label = "视频目标码率",
                    valueLabel = state.info.bitrateMbps?.let { "$it Mbps" },
                    adjustWithKey = { direction -> remoteBitratePosition((state.info.bitrateMbps ?: 2).toFloat() + direction) },
                )
            }
        }
    }
    BasicText(
        "这是视频编码目标；FEC 与传输开销另计。配置不代表实时吞吐，完整帧接收码率见画面统计。",
        modifier = Modifier.padding(start = 6.dp, top = 10.dp),
        style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.sp, color = Color.White.copy(alpha = 0.55f)),
    )

}

@Composable
private fun PeripheralPage(state: RemoteSessionState, keyboardEnabled: Boolean, onOpenKeyboard: () -> Unit) {
    val keyboards = state.runtime.physicalKeyboardNames
    val connection = when {
        keyboards == null -> "正在读取设备"
        keyboards.isEmpty() -> "未连接实体键盘"
        else -> "已连接 · ${keyboards.joinToString("、")}"
    }
    PanelCard {
        Column {
            RemoteValueRow("gamepad", "手柄", "状态未提供")
            OreachDivider()
            RemoteValueRow("keyboard", "键盘", connection, onClick = onOpenKeyboard.takeIf { keyboardEnabled },
                description = when {
                    state.watchOnly -> "当前仅观看"
                    keyboardEnabled -> "打开屏幕键盘"
                    else -> "当前会话未开放键盘输入"
                })
            OreachDivider()
            RemoteValueRow("mouse", "鼠标", "状态未提供")
        }
    }
    Spacer(Modifier.height(10.dp))
    PanelCard {
        Column {
            ToggleRow(
                icon = "mic",
                label = "麦克风",
                desc = "当前会话不支持麦克风",
                checked = state.micOn,
                onChange = {}, enabled = false,
            )
            OreachDivider()
            ToggleRow(
                label = "在「操作」顶部快捷栏显示",
                desc = "当前会话不支持麦克风",
                checked = state.micInQuickBar,
                onChange = {}, enabled = false,
            )
        }
    }
}

@Composable
private fun MorePage(
    state: RemoteSessionState,
    onNavigate: (RemotePanelPage) -> Unit,
    onToast: (String) -> Unit,
    onStartOperationGuide: () -> Unit,
) {
    PanelCard {
        RemoteValueRow(
            "globe",
            "网络状态",
            state.statistics.roundTripMs?.let { "$it ms RTT" } ?: "待测速",
            onClick = { onNavigate(RemotePanelPage.LINE) },
        )
    }
    Spacer(Modifier.height(10.dp))
    val relayable = false
    val why = when (state.info.path.source) {
        RemoteSource.OFFICIAL -> "官方线路不提供中转，换到自有服务器线路才行"
        RemoteSource.TAILSCALE -> "Tailscale 的中转由网络状态决定，当前会话无法手动切换"
        RemoteSource.SERVER -> "当前不支持会话内改走中转，请在下次连接前选择线路"
    }
    PanelCard {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph("swap", 20.dp, Color.White.copy(alpha = if (relayable) 1f else 0.5f), 1.7f)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f).graphicsLayer { alpha = if (relayable) 1f else 0.6f }) {
                BasicText("改走中转", style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 14.sp, color = Color.White))
                BasicText(why, style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 11.5.sp, lineHeight = 17.sp, color = Color.White.copy(alpha = 0.55f)))
            }
            OreachSwitch(
                checked = state.info.relay,
                onCheckedChange = {},
                modifier = Modifier.semantics { contentDescription = "改走中转" },
                enabled = relayable,
            )
        }
    }
    Spacer(Modifier.height(10.dp))
    PanelCard {
        Column {
            RemoteValueRow("pip", "小窗模式", onClick = { onNavigate(RemotePanelPage.PIP) })
            OreachDivider()
            RemoteValueRow(
                "hide",
                "自动隐藏工具栏",
                when (state.hideBar) {
                    HideBarMode.KEYMAP -> "按键映射启用时"
                    HideBarMode.NEVER -> "不隐藏"
                    HideBarMode.ALL -> "全局"
                },
                onClick = { onNavigate(RemotePanelPage.HIDE_BAR) },
            )
            OreachDivider()
            RemoteValueRow("sliders", "高级选项", onClick = { onToast("高级选项暂未开放") })
            OreachDivider()
            RemoteValueRow("hand", "操控指南", onClick = onStartOperationGuide)
        }
    }
}

@Composable
private fun PipPage(state: RemoteSessionState) {
    PanelCard {
        Column {
            RemoteValueRow("pip", "进入小窗模式", if (state.actions.enterPip == null) "当前不可用" else null, onClick = state::requestPip, enabled = state.actions.enterPip != null, chevron = false)
            OreachDivider()
            ToggleRow(
                icon = "desk",
                label = "后台运行自动进入小窗",
                desc = "当前平台不可用",
                checked = state.autoPip,
                onChange = {}, enabled = false,
            )
            OreachDivider()
            ToggleRow(
                label = "在「操作」顶部快捷栏显示",
                desc = "开启后可以在顶部快捷栏一键进入小窗",
                checked = state.pipInQuickBar,
                onChange = { state.pipInQuickBar = it },
            )
        }
    }
}

@Composable
private fun HideBarPage(state: RemoteSessionState) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        HideBarMode.entries.forEach { mode ->
            OreachChoiceRow(
                label = mode.label,
                selected = state.hideBar == mode,
                onClick = { state.hideBar = mode },
            )
        }
    }
    BasicText(
        "隐藏后右上角只留一个小圆钮，点一下展开「操作」。",
        modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 10.dp),
        style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.sp, lineHeight = 19.sp, color = Color.White.copy(alpha = 0.55f)),
    )
}

@Composable
private fun SystemPage(
    state: RemoteSessionState,
    input: RemoteInputController,
    onConfirmPower: (Boolean) -> Unit,
) {
    val keyboardEnabled = input.enabled && state.actions.keyboardAvailable
    PanelCard {
        Column {
            RemoteValueRow("lock", "锁定桌面", onClick = { input.chord("Win+L") }, enabled = keyboardEnabled, chevron = false)
            OreachDivider()
            RemoteValueRow("restart", "重启电脑", onClick = { onConfirmPower(true) }, enabled = state.canControl && state.actions.power != null, chevron = false)
            OreachDivider()
            RemoteValueRow("power", "关机", onClick = { onConfirmPower(false) }, enabled = state.canControl && state.actions.power != null, chevron = false)
        }
    }
    Spacer(Modifier.height(10.dp))
    PanelCard {
        RemoteValueRow("chart", "任务管理器", onClick = { input.chord("Ctrl+Shift+Esc") }, enabled = keyboardEnabled, chevron = false)
    }
}

@Composable
private fun LatencyInline(ms: Int?) {
    val level = when {
        ms == null -> 0
        ms <= 60 -> 3
        ms <= 120 -> 2
        else -> 1
    }
    val color = when (level) {
        3 -> RemotePalette.green
        2 -> RemotePalette.orange
        else -> RemotePalette.red
    }
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        repeat(3) { index ->
            Box(
                Modifier
                    .width(2.5.dp)
                    .height((4 + index * 3).dp)
                    .background(if (index < level) color else Color.White.copy(alpha = 0.2f), RoundedCornerShape(1.dp)),
            )
        }
        Spacer(Modifier.width(3.dp))
        BasicText(ms?.let { "$it ms" } ?: "待测速", style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.sp, color = Color.White.copy(alpha = 0.86f)))
    }
}

fun sourceColor(source: RemoteSource): Color = when (source) {
    RemoteSource.OFFICIAL -> RemotePalette.blue
    RemoteSource.SERVER -> Color(0xFF1FB57A)
    RemoteSource.TAILSCALE -> RemotePalette.purple
}

/** 自定义码率 2–500 Mbps 的对数刻度：0–100 的位置 ↔ 码率。 */
fun remoteBitrateFromPosition(position: Float): Int {
    val p = position.coerceIn(0f, 100f)
    val mbps = 2.0 * 250.0.pow((p / 100.0)).toFloat()
    val step = when {
        mbps < 50 -> 1
        mbps < 200 -> 5
        else -> 10
    }
    return ((mbps / step).roundToInt() * step).coerceIn(2, 500)
}

fun remoteBitratePosition(bitrate: Float): Float {
    val b = bitrate.coerceIn(2f, 500f)
    return (100.0 * kotlin.math.ln(b / 2f) / kotlin.math.ln(250f)).toFloat().coerceIn(0f, 100f)
}

@Composable
internal fun CapabilityHint(label: String) {
    BasicText("$label：当前平台不可用", Modifier.padding(6.dp), style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.sp, color = RemotePalette.white55))
}
