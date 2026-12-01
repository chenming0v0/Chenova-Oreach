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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    onEcho: (String) -> Unit,
    onToast: (String) -> Unit,
    onMinimize: () -> Unit,
    onExit: () -> Unit,
    onConfirmPower: (restart: Boolean) -> Unit,
    onStartOperationGuide: () -> Unit,
    onEditKeymap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(RemotePalette.panel)
            .border(1.dp, Color.White.copy(alpha = 0.07f)),
    ) {
        if (state.page != RemotePanelPage.MAIN) {
            Box(Modifier.fillMaxWidth().height(46.dp)) {
                SinkBox(
                    onClick = onBack,
                    modifier = Modifier.align(Alignment.CenterStart).padding(start = 6.dp).size(32.dp),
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
                    style = TextStyle(fontSize = 15.sp, color = Color.White),
                )
            }
        }
        if (state.page == RemotePanelPage.KEYMAP_SETTINGS) {
            KeymapSettingsPage(
                state = keymap,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            return@Column
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 12.dp, end = 12.dp, top = if (state.page == RemotePanelPage.MAIN) 12.dp else 0.dp, bottom = 18.dp),
        ) {
            when (state.page) {
                RemotePanelPage.MAIN -> MainPage(
                    state = state,
                    keymap = keymap,
                    onNavigate = onNavigate,
                    onEcho = onEcho,
                    onToast = onToast,
                    onMinimize = onMinimize,
                    onExit = onExit,
                    onEditKeymap = onEditKeymap,
                )
                RemotePanelPage.LINE -> LinePage(state = state, onToast = onToast)
                RemotePanelPage.DISPLAY -> DisplayPage(state = state)
                RemotePanelPage.PERIPH -> PeripheralPage(state = state)
                RemotePanelPage.MORE -> MorePage(
                    state = state,
                    onNavigate = onNavigate,
                    onToast = onToast,
                    onStartOperationGuide = onStartOperationGuide,
                )
                RemotePanelPage.PIP -> PipPage(state = state, onMinimize = onMinimize)
                RemotePanelPage.HIDE_BAR -> HideBarPage(state = state)
                RemotePanelPage.SYS -> SystemPage(
                    state = state,
                    onEcho = onEcho,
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
    onEcho: (String) -> Unit,
    onToast: (String) -> Unit,
    onMinimize: () -> Unit,
    onExit: () -> Unit,
    onEditKeymap: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        QuickTile("exit", "退出远控") { onExit() }
        QuickTile("rotate", "旋转屏幕") { onToast("远控画面保持横屏") }
        QuickTile("volume", "声音", state.soundOn) { state.toggleSound() }
        QuickTile("eye", "仅观看", state.watchOnly) { state.toggleWatch() }
        if (state.micInQuickBar) {
            QuickTile("mic", "麦克风", state.micOn) { state.toggleMic() }
        }
        if (state.pipInQuickBar) {
            QuickTile("pip", "小窗模式") { onMinimize() }
        }
        QuickTile("expand", "全屏窗口", state.fullscreen) { state.toggleFullscreen() }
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
                    style = TextStyle(fontSize = 14.sp, lineHeight = 18.sp, color = Color.White),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                BasicText(
                    "${path.label} · ${if (state.info.relay) "中转" else "打洞直连"}",
                    style = TextStyle(fontSize = 11.5.sp, lineHeight = 17.sp, color = Color.White.copy(alpha = 0.55f)),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            LatencyInline(state.info.currentLatency)
            Glyph("chev-r", 16.dp, Color.White.copy(alpha = 0.4f), 2f)
        }
    }

    RemoteSectionTitle("操作")
    PanelCard {
        KeymapPanelRows(
            state = keymap,
            onEdit = onEditKeymap,
            onSettings = { onNavigate(RemotePanelPage.KEYMAP_SETTINGS) },
        )
    }
    Spacer(Modifier.height(10.dp))
    PanelCard {
        Column {
            Box(Modifier.padding(10.dp)) {
                OreachSegmented(
                    options = listOf(SegmentOption("屏幕触控"), SegmentOption("鼠标指针")),
                    selectedIndex = if (state.touchMode == TouchMode.TOUCH) 0 else 1,
                    onSelect = {
                        state.touchMode = if (it == 0) TouchMode.TOUCH else TouchMode.POINTER
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            OreachDivider()
            if (state.touchMode == TouchMode.POINTER) {
                ToggleRow(
                    label = "显示鼠标按键",
                    checked = state.showMouseButtons,
                    onChange = { state.showMouseButtons = it },
                )
            } else {
                ToggleRow(
                    label = "平板触控模式",
                    desc = "支持多点触控，玩触屏版游戏时建议开启",
                    checked = state.tabletMode,
                    onChange = { state.tabletMode = it },
                )
                OreachDivider()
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
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Glyph(icon, 24.dp, Color.White, 1.8f)
        Spacer(Modifier.height(5.dp))
        BasicText(label, style = TextStyle(fontSize = 11.sp, color = Color.White))
    }
}

@Composable
private fun LinePage(state: RemoteSessionState, onToast: (String) -> Unit) {
    val path = state.info.path
    BasicText(
        "现在经 ${path.name}（${if (state.info.relay) "中转" else "打洞直连"}），换线路时画面不中断。",
        modifier = Modifier.padding(start = 6.dp, end = 6.dp, bottom = 10.dp),
        style = TextStyle(fontSize = 12.sp, lineHeight = 19.sp, color = Color.White.copy(alpha = 0.55f)),
    )
    if (state.info.lines.isEmpty()) {
        BasicText(
            "这次经 ${path.name}（${path.label}）连接，线路由服务器决定。",
            modifier = Modifier.padding(6.dp),
            style = TextStyle(fontSize = 12.sp, lineHeight = 19.sp, color = Color.White.copy(alpha = 0.55f)),
        )
        return
    }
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
                            style = TextStyle(fontSize = 14.sp, color = Color.White),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (line.sub.isNotEmpty()) {
                            BasicText(
                                line.sub,
                                style = TextStyle(fontSize = 11.5.sp, color = Color.White.copy(alpha = 0.55f)),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    line.latencyMs?.let { LatencyInline(it) }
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
    RemoteSectionTitle("帧率与画面")
    OreachSegmented(
        options = listOf(SegmentOption("30 帧"), SegmentOption("60 帧"), SegmentOption("90 帧"), SegmentOption("144 帧")),
        selectedIndex = listOf(30, 60, 90, 144).indexOf(state.info.fps).coerceAtLeast(0),
        onSelect = { state.setFps(listOf(30, 60, 90, 144)[it]) },
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(10.dp))
    OreachSegmented(
        options = listOf(SegmentOption("预设画质"), SegmentOption("自定义码率")),
        selectedIndex = if (state.info.qualityMode == RemoteQualityMode.PRESET) 0 else 1,
        onSelect = {
            state.setQualityMode(if (it == 0) RemoteQualityMode.PRESET else RemoteQualityMode.CUSTOM)
        },
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(10.dp))
    if (state.info.qualityMode == RemoteQualityMode.PRESET) {
        OreachSegmented(
            options = listOf(
                SegmentOption("自动"),
                SegmentOption("高清", "8M"),
                SegmentOption("超清", "14M"),
                SegmentOption("原画", "30M"),
            ),
            selectedIndex = listOf("自动", "高清", "超清", "原画").indexOf(state.info.quality).coerceAtLeast(0),
            onSelect = { state.setQuality(listOf("自动", "高清", "超清", "原画")[it]) },
            modifier = Modifier.fillMaxWidth(),
            tall = true,
        )
    } else {
        PanelCard {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BasicText("码率", modifier = Modifier.weight(1f), style = TextStyle(fontSize = 14.sp, color = Color.White))
                    BasicText(
                        "${state.info.bitrateMbps} Mbps",
                        style = TextStyle(fontSize = 12.5.sp, color = Color.White.copy(alpha = 0.55f)),
                    )
                }
                OreachSlider(
                    value = remoteBitratePosition(state.info.bitrateMbps.toFloat()),
                    onValueChange = { state.setBitrate(remoteBitrateFromPosition(it)) },
                    modifier = Modifier.fillMaxWidth(),
                    valueRange = 0f..100f,
                )
            }
        }
    }
    BasicText(
        "用流量时预计每分钟约 ${state.estimatedTrafficText}",
        modifier = Modifier.padding(start = 6.dp, top = 10.dp),
        style = TextStyle(fontSize = 12.sp, color = Color.White.copy(alpha = 0.55f)),
    )

    RemoteSectionTitle("多显示屏")
    PanelCard {
        Column {
            Row(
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
                BasicText("显示屏 1（主屏）", style = TextStyle(fontSize = 14.sp, color = Color.White))
            }
            OreachDivider()
            RemoteValueRow(null, "分辨率", "跟随被控端（1920×1080）")
            OreachDivider()
            RemoteValueRow(null, "缩放", "100%（推荐）")
        }
    }
    Spacer(Modifier.height(10.dp))
    PanelCard {
        ToggleRow(
            icon = "pip",
            label = "自适应防遮挡",
            desc = "开启后画面会避开摄像头挖孔等遮挡区域",
            checked = state.notchAdaptive,
            onChange = { state.notchAdaptive = it },
        )
    }
}

@Composable
private fun PeripheralPage(state: RemoteSessionState) {
    PanelCard {
        Column {
            RemoteValueRow("gamepad", "手柄", "未连接")
            OreachDivider()
            RemoteValueRow("keyboard", "键盘", "未连接")
            OreachDivider()
            RemoteValueRow("mouse", "鼠标", "未连接")
        }
    }
    Spacer(Modifier.height(10.dp))
    PanelCard {
        Column {
            ToggleRow(
                icon = "mic",
                label = "麦克风",
                checked = state.micOn,
                onChange = { state.micOn = it },
            )
            OreachDivider()
            ToggleRow(
                label = "在「操作」顶部快捷栏显示",
                desc = "开启后可以在顶部快捷栏直接开关麦克风",
                checked = state.micInQuickBar,
                onChange = { state.micInQuickBar = it },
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
            "${state.info.currentLatency} ms",
            onClick = { onNavigate(RemotePanelPage.LINE) },
        )
    }
    Spacer(Modifier.height(10.dp))
    val relayable = state.info.path.relayable
    val why = when {
        relayable -> "打洞不稳时改由服务器中转，只对这次远控生效"
        state.info.path.source == RemoteSource.OFFICIAL -> "官方线路不提供中转，换到自有服务器线路才行"
        else -> "Tailscale 走 DERP 就是中转，在「线路」里选 DERP 即可"
    }
    PanelCard {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph("swap", 20.dp, Color.White.copy(alpha = if (relayable) 1f else 0.5f), 1.7f)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f).graphicsLayer { alpha = if (relayable) 1f else 0.6f }) {
                BasicText("改走中转", style = TextStyle(fontSize = 14.sp, color = Color.White))
                BasicText(why, style = TextStyle(fontSize = 11.5.sp, lineHeight = 17.sp, color = Color.White.copy(alpha = 0.55f)))
            }
            OreachSwitch(
                checked = state.info.relay,
                onCheckedChange = {
                    if (relayable) {
                        state.setRelay(it)
                        onToast(if (it) "已改由 ${state.info.path.name} 中转" else "已改回打洞直连")
                    }
                },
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
                state.hideBar.label,
                onClick = { onNavigate(RemotePanelPage.HIDE_BAR) },
            )
            OreachDivider()
            RemoteValueRow("sliders", "高级选项", onClick = { onToast("高级选项") })
            OreachDivider()
            RemoteValueRow("hand", "操控指南", onClick = onStartOperationGuide)
        }
    }
}

@Composable
private fun PipPage(state: RemoteSessionState, onMinimize: () -> Unit) {
    PanelCard {
        Column {
            RemoteValueRow("pip", "进入小窗模式", onClick = onMinimize)
            OreachDivider()
            ToggleRow(
                icon = "desk",
                label = "后台运行自动进入小窗",
                desc = "切到别的应用时，远控画面自动缩成小窗",
                checked = state.autoPip,
                onChange = { state.autoPip = it },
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
        modifier = Modifier.padding(start = 8.dp, top = 10.dp),
        style = TextStyle(fontSize = 12.sp, lineHeight = 19.sp, color = Color.White.copy(alpha = 0.55f)),
    )
}

@Composable
private fun SystemPage(
    state: RemoteSessionState,
    onEcho: (String) -> Unit,
    onConfirmPower: (Boolean) -> Unit,
) {
    PanelCard {
        Column {
            RemoteValueRow("lock", "锁定桌面", onClick = { onEcho("Win + L") })
            OreachDivider()
            RemoteValueRow("restart", "重启电脑", onClick = { onConfirmPower(true) })
            OreachDivider()
            RemoteValueRow("power", "关机", onClick = { onConfirmPower(false) })
        }
    }
    Spacer(Modifier.height(10.dp))
    PanelCard {
        RemoteValueRow("chart", "任务管理器", onClick = { onEcho("Ctrl + Shift + Esc") })
    }
}

@Composable
private fun LatencyInline(ms: Int) {
    val level = when {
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
        BasicText("$ms ms", style = TextStyle(fontSize = 12.sp, color = Color.White.copy(alpha = 0.86f)))
    }
}

fun sourceColor(source: RemoteSource): Color = when (source) {
    RemoteSource.OFFICIAL -> RemotePalette.blue
    RemoteSource.SERVER -> Color(0xFF1FB57A)
    RemoteSource.TAILSCALE -> RemotePalette.purple
}

/* —— 键盘面板：输入法 / 快捷键 / 电脑键盘 —— */

private val imeRows = listOf(
    "qwertyuiop" to "1234567890",
    "asdfghjkl" to "~!@#%^&*?",
    "zxcvbnm" to "()-_:;/",
)

private val shortcutItems = listOf(
    "Alt+Space" to "窗口菜单",
    "Ctrl+Alt+A" to "截图",
    "Ctrl+Shift+Esc" to "任务管理器",
    "Caps Lock" to "大小写锁定",
    "Ctrl+C" to "复制",
    "Ctrl+V" to "粘贴",
    "Ctrl+X" to "剪切",
    "Ctrl+A" to "全选",
    "Ctrl+Z" to "撤销",
    "Ctrl+S" to "保存",
    "Win" to "开始",
    "Win+D" to "显示桌面",
    "Win+Tab" to "切换窗口",
    "Win+L" to "锁定屏幕",
)

private data class PcKey(val label: String, val key: String = label, val weight: Float = 1f)

private val pcFirstPage = listOf(
    listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").map { PcKey(it) },
    listOf("Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P").map { PcKey(it) },
    listOf("A", "S", "D", "F", "G", "H", "J", "K", "L").map { PcKey(it) } + PcKey("⌫", "Backspace"),
    listOf("Z", "X", "C", "V", "B", "N", "M").map { PcKey(it) } +
        PcKey("Space", "Space", 1.5f) + PcKey("Enter", "Enter", 1.5f),
)

private val pcSecondPage = listOf(
    listOf(
        PcKey("- _", "-"), PcKey("= +", "="), PcKey("[ {", "["), PcKey("] }", "]"),
        PcKey("\\ |", "\\"), PcKey("; :", ";"), PcKey("' \"", "'"), PcKey(", <", ","),
        PcKey(". >", "."), PcKey("/ ?", "/"),
    ),
    listOf("F1", "F2", "F3", "F4", "PrtSc", "ScrLk", "Pause", "Esc", "Tab").map { PcKey(it) } +
        PcKey("` ~", "`"),
    listOf("F5", "F6", "F7", "F8", "Ins", "Home", "PgUp").map { PcKey(it) } +
        PcKey("Caps", "CapsLock") + PcKey("▲", "↑") + PcKey(""),
    listOf("F9", "F10", "F11", "F12", "Del", "End", "PgDn").map { PcKey(it) } +
        PcKey("◀", "←") + PcKey("▼", "↓") + PcKey("▶", "→"),
)

@Composable
fun RemoteKeyboardPanel(
    state: RemoteSessionState,
    onEcho: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(RemotePalette.keyboard)
            .border(1.dp, Color.White.copy(alpha = 0.08f)),
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().height(40.dp).background(RemotePalette.keyboardHead),
        ) {
            Row(
                modifier = Modifier.align(Alignment.Center),
                horizontalArrangement = Arrangement.spacedBy(60.dp),
            ) {
                RemoteKeyboardTab.entries.forEach { tab ->
                    val on = state.keyboardTab == tab
                    Box(
                        modifier = Modifier
                            .height(40.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { state.keyboardTab = tab },
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(
                            tab.label,
                            style = TextStyle(
                                fontSize = 14.5.sp,
                                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (on) RemotePalette.blue else Color.White.copy(alpha = 0.75f),
                            ),
                        )
                        if (on) {
                            Box(
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .height(2.5.dp)
                                    .background(RemotePalette.blue, RoundedCornerShape(2.dp)),
                            )
                        }
                    }
                }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 34.dp)
                    .size(26.dp)
                    .background(Color(0xFFE9E9EC), CircleShape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onClose,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Glyph("close", 14.dp, Color(0xFF161618), 2.8f)
            }
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(start = 34.dp, end = 34.dp, top = 8.dp, bottom = 10.dp),
        ) {
            when (state.keyboardTab) {
                RemoteKeyboardTab.IME -> ImeKeyboard(onEcho = onEcho, onClose = onClose)
                RemoteKeyboardTab.SHORTCUTS -> ShortcutKeyboard(onEcho = onEcho)
                RemoteKeyboardTab.PC -> PcKeyboard(state = state, onEcho = onEcho)
                null -> Unit
            }
        }
    }
}

@Composable
private fun ImeKeyboard(onEcho: (String) -> Unit, onClose: () -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText("手机输入法", style = TextStyle(fontSize = 12.sp, color = Color.White.copy(alpha = 0.6f)))
            Spacer(Modifier.width(18.dp))
            Glyph("keyboard", 18.dp, Color.White.copy(alpha = 0.78f), 1.7f)
            Spacer(Modifier.width(18.dp))
            Glyph("mic", 18.dp, Color.White.copy(alpha = 0.78f), 1.7f)
            Spacer(Modifier.weight(1f))
            BasicText(
                "收起",
                modifier = Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onClose() },
                style = TextStyle(fontSize = 12.5.sp, color = Color.White.copy(alpha = 0.85f)),
            )
        }
        ImeRow(chars = imeRows[0].first, hints = imeRows[0].second, onEcho = onEcho)
        ImeRow(chars = imeRows[1].first, hints = imeRows[1].second, onEcho = onEcho, inset = true)
        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ImeFunctionKey("⇧", "Shift", 1.4f, onEcho)
            imeRows[2].first.forEachIndexed { index, char ->
                ImeKey(
                    label = char.toString(),
                    hint = imeRows[2].second[index].toString(),
                    modifier = Modifier.weight(1f),
                    onClick = { onEcho("输入 $char") },
                )
            }
            ImeFunctionKey("", "Backspace", 1.4f, onEcho, icon = "backspace")
        }
        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ImeFunctionKey("符", "符号", 1.4f, onEcho)
            ImeFunctionKey("123", "数字", 1.4f, onEcho)
            ImeKey(label = "，", modifier = Modifier.weight(1f), onClick = { onEcho("输入 ，") })
            ImeKey(label = "空格", modifier = Modifier.weight(3.4f), onClick = { onEcho("输入 空格") })
            ImeKey(label = "。", modifier = Modifier.weight(1f), onClick = { onEcho("输入 。") })
            ImeFunctionKey("中/英", "中/英", 1.7f, onEcho)
            ImeFunctionKey("回车", "回车", 1.7f, onEcho, primary = true)
        }
    }
}

@Composable
private fun ColumnScope.ImeRow(chars: String, hints: String, onEcho: (String) -> Unit, inset: Boolean = false) {
    Row(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .padding(horizontal = if (inset) 20.dp else 0.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        chars.forEachIndexed { index, char ->
            ImeKey(
                label = char.toString(),
                hint = hints.getOrNull(index)?.toString(),
                modifier = Modifier.weight(1f),
                onClick = { onEcho("输入 $char") },
            )
        }
    }
}

@Composable
private fun ImeKey(
    label: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(
        if (pressed) Color(0xFF45454C) else Color(0xFF3A3A3F),
        spring(stiffness = 1000f),
        label = "ime-key",
    )
    Box(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(9.dp))
            .background(bg)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        hint?.let {
            BasicText(
                it,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 1.dp),
                style = TextStyle(fontSize = 9.sp, color = Color.White.copy(alpha = 0.5f)),
            )
        }
        BasicText(label, style = TextStyle(fontSize = if (label.length > 1) 13.sp else 16.sp, color = Color.White))
    }
}

@Composable
private fun RowScope.ImeFunctionKey(
    label: String,
    send: String,
    weight: Float,
    onEcho: (String) -> Unit,
    icon: String? = null,
    primary: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(
        if (pressed) Color(0xFF45454C) else if (primary) RemotePalette.blue else Color(0xFF2A2A2E),
        spring(stiffness = 1000f),
        label = "ime-fn",
    )
    Box(
        modifier = Modifier
            .weight(weight)
            .fillMaxSize()
            .clip(RoundedCornerShape(9.dp))
            .background(bg)
            .clickable(
                interactionSource = interaction,
                indication = null,
            ) { onEcho("输入 $send") },
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) {
            Glyph(icon, 18.dp, Color.White, 1.7f)
        } else {
            BasicText(label, style = TextStyle(fontSize = 13.sp, color = Color.White))
        }
    }
}

@Composable
private fun ShortcutKeyboard(onEcho: (String) -> Unit) {
    val cells = buildList {
        add(ShortcutCell("编辑", "编辑快捷键", true, null))
        shortcutItems.forEach { (key, desc) -> add(ShortcutCell(key, desc, false, key)) }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        cells.chunked(5).forEach { row ->
            Row(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                row.forEach { cell ->
                    ShortcutTile(
                        cell = cell,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            cell.key?.let { onEcho(it.replace("+", " + ")) }
                        },
                    )
                }
            }
        }
    }
}

private data class ShortcutCell(val label: String, val desc: String, val edit: Boolean, val key: String?)

@Composable
private fun ShortcutTile(
    cell: ShortcutCell,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(
        if (pressed) Color(0xFF45454C) else Color(0xFF2C2C30),
        spring(stiffness = 1000f),
        label = "shortcut",
    )
    Column(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(12.dp))
            .then(
                if (cell.edit) {
                    Modifier.drawBehind {
                        drawRoundRect(
                            color = RemotePalette.blue.copy(alpha = 0.55f),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx()),
                            style = Stroke(
                                width = 1.5.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())),
                            ),
                        )
                    }
                } else {
                    Modifier.background(bg)
                },
            )
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (cell.edit) {
            Glyph("pencil", 18.dp, RemotePalette.blue, 1.8f)
            Spacer(Modifier.height(3.dp))
            BasicText(cell.label, style = TextStyle(fontSize = 11.5.sp, color = RemotePalette.blue))
        } else {
            BasicText(
                cell.label,
                style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            BasicText(
                cell.desc,
                style = TextStyle(fontSize = 11.5.sp, color = Color.White.copy(alpha = 0.6f)),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PcKeyboard(state: RemoteSessionState, onEcho: (String) -> Unit) {
    val modifiers = listOf("Ctrl", "Shift", "Alt", "Win")
    val rows = if (state.keyboardPage == 0) pcFirstPage else pcSecondPage
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PcComboKey(
                combo = state.comboMode,
                modifier = Modifier.weight(1.7f),
                onClick = {
                    state.comboMode = !state.comboMode
                    if (!state.comboMode) state.modifiers = emptyList()
                },
            )
            modifiers.forEach { modifier ->
                val on = modifier in state.modifiers
                PcKeycap(
                    label = if (modifier == "Win") null else modifier,
                    icon = if (modifier == "Win") "win" else null,
                    modifier = Modifier.weight(2f),
                    highlighted = on,
                    onClick = {
                        state.modifiers = if (on) {
                            state.modifiers.filterNot { it == modifier }
                        } else {
                            modifiers.filter { it == modifier || it in state.modifiers }
                        }
                    },
                )
            }
        }
        rows.forEach { row ->
            Row(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                row.forEach { key ->
                    if (key.label.isEmpty()) {
                        Spacer(Modifier.weight(key.weight))
                    } else {
                        PcKeycap(
                            label = key.label,
                            modifier = Modifier.weight(key.weight),
                            onClick = {
                                val keys = state.modifiers + key.key
                                onEcho(keys.joinToString(" + "))
                                if (!state.comboMode) state.modifiers = emptyList()
                            },
                        )
                    }
                }
            }
        }
        Row(
            modifier = Modifier.height(8.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(2) { index ->
                Box(
                    Modifier
                        .padding(horizontal = 4.dp)
                        .width(if (state.keyboardPage == index) 26.dp else 18.dp)
                        .height(4.dp)
                        .background(
                            if (state.keyboardPage == index) Color.White else Color.White.copy(alpha = 0.3f),
                            RoundedCornerShape(2.dp),
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { state.keyboardPage = index },
                )
            }
        }
    }
}

@Composable
private fun PcComboKey(
    combo: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(8.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(18.dp)
                .then(
                    if (combo) {
                        Modifier.background(RemotePalette.blue, RoundedCornerShape(5.dp))
                    } else {
                        Modifier.border(1.6.dp, Color.White.copy(alpha = 0.7f), RoundedCornerShape(5.dp))
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (combo) Glyph("check", 13.dp, Color.White, 3f)
        }
        BasicText("组合键模式", style = TextStyle(fontSize = 13.sp, color = Color.White))
    }
}

@Composable
private fun PcKeycap(
    label: String?,
    modifier: Modifier,
    highlighted: Boolean = false,
    icon: String? = null,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(
        if (highlighted) RemotePalette.blue else if (pressed) Color(0xFF45454C) else Color(0xFF2C2C30),
        spring(stiffness = 1000f),
        label = "pc-key",
    )
    Box(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) {
            Glyph(icon, 17.dp, Color.White, 1.8f)
        } else {
            BasicText(label.orEmpty(), style = TextStyle(fontSize = 13.5.sp, color = Color.White))
        }
    }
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
