// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.guide.GuideTargets
import io.github.chenming0v0.oreach.ui.guide.guideTarget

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
    onFileTransfer: () -> Unit,
    onWatchMode: () -> Unit,
    modifier: Modifier = Modifier,
    guideTargets: GuideTargets? = null,
) {
    if (!ui.expanded) return
    Box(modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClose,
                ),
        )
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 48.dp, end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.Top,
        ) {
            ui.section?.let { section ->
                ControlSubmenu(
                    state = state,
                    section = section,
                    onToast = onToast,
                )
            }
            ControlMainMenu(
                state = state,
                ui = ui,
                onMinimize = onMinimize,
                onExit = onExit,
                onFullscreen = onFullscreen,
                guideTargets = guideTargets,
            )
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
    guideTargets: GuideTargets? = null,
) {
    Column(
        modifier = Modifier
            .width(230.dp)
            .shadow(18.dp, RoundedCornerShape(14.dp))
            .clip(RoundedCornerShape(14.dp))
            .background(OreachDialogColor)
            .border(1.dp, Color.White.copy(alpha = 0.07f), RoundedCornerShape(14.dp))
            .padding(6.dp),
    ) {
        ControlSection.entries.forEach { section ->
            val end = when (section) {
                ControlSection.ROUTE -> state.info.path.name
                ControlSection.QUALITY -> state.info.qualityLabel
                ControlSection.WINDOW -> state.info.viewMode
                ControlSection.SOUND -> "${state.volume.toInt()}%"
                ControlSection.SECURITY -> null
                ControlSection.TOOLS -> null
            }
            ControlMenuRow(
                icon = section.icon,
                label = section.title,
                end = end,
                active = ui.section == section,
                guideModifier = when (section) {
                    ControlSection.ROUTE -> guideTargets?.let {
                        Modifier.guideTarget(it, GuideTargetIds.CC_ROUTE)
                    } ?: Modifier
                    ControlSection.QUALITY -> guideTargets?.let {
                        Modifier.guideTarget(it, GuideTargetIds.CC_IMAGE)
                    } ?: Modifier
                    else -> Modifier
                },
                onClick = { ui.section = if (ui.section == section) null else section },
            )
        }
        PopSeparator()
        ControlMenuRow(
            icon = "expand",
            label = "全屏",
            end = "Ctrl+Alt+F",
            onClick = onFullscreen,
        )
        ControlMenuRow(
            icon = "min",
            label = "最小化到后台",
            guideModifier = guideTargets?.let {
                Modifier.guideTarget(it, GuideTargetIds.CC_MIN)
            } ?: Modifier,
            onClick = onMinimize,
        )
        PopSeparator()
        ControlMenuRow(
            icon = "exit",
            label = "退出远控",
            danger = true,
            onClick = onExit,
        )
    }
}

private val OreachDialogColor = Color(0xFF2A2A2A)

@Composable
private fun ControlMenuRow(
    icon: String,
    label: String,
    end: String? = null,
    active: Boolean = false,
    danger: Boolean = false,
    guideModifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(if (active) Color.White.copy(alpha = 0.08f) else Color.Transparent)
            .then(guideModifier)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Glyph(icon, 18.dp, if (danger) RemotePalette.red else Color.White, 1.7f)
        BasicText(
            label,
            modifier = Modifier.weight(1f),
            style = TextStyle(
                fontSize = 14.sp,
                color = if (danger) RemotePalette.red else Color.White,
            ),
        )
        if (end != null) {
            BasicText(
                end,
                style = TextStyle(fontSize = 12.5.sp, color = Color.White.copy(alpha = 0.55f)),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Glyph("chev-r", 14.dp, Color.White.copy(alpha = 0.4f), 2f)
    }
}

@Composable
private fun ControlSubmenu(
    state: RemoteSessionState,
    section: ControlSection,
    onToast: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .width(270.dp)
            .shadow(18.dp, RoundedCornerShape(14.dp))
            .clip(RoundedCornerShape(14.dp))
            .background(OreachDialogColor)
            .border(1.dp, Color.White.copy(alpha = 0.07f), RoundedCornerShape(14.dp))
            .padding(6.dp),
    ) {
        when (section) {
            ControlSection.ROUTE -> RouteSubmenu(state, onToast)
            ControlSection.QUALITY -> QualitySubmenu(state)
            ControlSection.WINDOW -> WindowSubmenu(state)
            ControlSection.SOUND -> SoundSubmenu(state)
            ControlSection.SECURITY -> SecuritySubmenu(state)
            ControlSection.TOOLS -> ToolsSubmenu(
                onFileTransfer = { onToast("文件传输") },
                onWatchMode = { onToast("启用观看模式") },
            )
        }
    }
}

@Composable
private fun RouteSubmenu(state: RemoteSessionState, onToast: (String) -> Unit) {
    val lines = state.info.lines
    if (lines.isEmpty()) {
        BasicText(
            "这次经 ${state.info.path.name}（${state.info.path.label}）连接，线路由服务器决定",
            modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 10.dp),
            style = TextStyle(fontSize = 13.sp, lineHeight = 20.sp, color = Color.White.copy(alpha = 0.55f)),
        )
        return
    }
    BasicText(
        "${if (state.info.relay) "当前走中转" else "当前打洞直连"}，选一条换过去",
        modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 4.dp),
        style = TextStyle(fontSize = 12.sp, color = Color.White.copy(alpha = 0.55f)),
    )
    lines.forEach { line ->
        PopCheckRow(
            label = line.name,
            end = line.latencyMs?.let { "$it ms" },
            checked = state.info.lineId == line.id,
        ) {
            val message = state.switchLine(line)
            if (message != null) onToast(message)
        }
    }
}

@Composable
private fun QualitySubmenu(state: RemoteSessionState) {
    val presets = listOf("自动（高清）", "原画", "超清", "高清")
    val custom = state.info.qualityMode == RemoteQualityMode.CUSTOM
    presets.forEach { quality ->
        PopCheckRow(
            label = quality,
            checked = !custom && state.info.quality == quality,
            onClick = { state.setQuality(quality) },
        )
    }
    PopCheckRow(
        label = "自定义码率",
        end = "${state.info.bitrateMbps} Mbps",
        checked = custom,
        onClick = { state.setBitrate(state.info.bitrateMbps) },
    )
    Box(Modifier.padding(start = 36.dp, end = 10.dp, bottom = 10.dp)) {
        OreachSlider(
            value = remoteBitratePosition(state.info.bitrateMbps.toFloat()),
            onValueChange = { state.setBitrate(remoteBitrateFromPosition(it)) },
            modifier = Modifier.fillMaxWidth(),
            valueRange = 0f..100f,
        )
    }
    PopSeparator()
    listOf(144, 90, 60, 30).forEach { fps ->
        PopCheckRow(
            label = "$fps 帧",
            checked = state.info.fps == fps,
            onClick = { state.setFps(fps) },
        )
    }
}

@Composable
private fun WindowSubmenu(state: RemoteSessionState) {
    listOf("自适应", "实际大小 1:1", "小窗模式").forEach { mode ->
        PopCheckRow(
            label = mode,
            checked = state.info.viewMode == mode,
            onClick = { state.setViewMode(mode) },
        )
    }
}

@Composable
private fun SoundSubmenu(state: RemoteSessionState) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Glyph("volume", 16.dp, Color.White, 1.7f)
        BasicText("音量", style = TextStyle(fontSize = 14.sp, color = Color.White))
        Spacer(Modifier.weight(1f))
        BasicText(
            "${state.volume.toInt()}%",
            style = TextStyle(fontSize = 12.5.sp, color = Color.White.copy(alpha = 0.55f)),
        )
    }
    Box(Modifier.padding(horizontal = 10.dp)) {
        OreachSlider(
            value = state.volume,
            onValueChange = { state.volume = it },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun SecuritySubmenu(state: RemoteSessionState) {
    RemotePref.entries.forEach { pref ->
        PopCheckRow(
            label = pref.label,
            checked = state.prefs[pref] ?: false,
            onClick = { state.togglePref(pref) },
        )
    }
}

@Composable
private fun ToolsSubmenu(
    onFileTransfer: () -> Unit,
    onWatchMode: () -> Unit,
) {
    PopIconRow(icon = "folder", label = "文件传输", onClick = onFileTransfer)
    PopIconRow(icon = "play", label = "启用观看模式", onClick = onWatchMode)
}

@Composable
private fun PopCheckRow(
    label: String,
    checked: Boolean,
    end: String? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(9.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.width(16.dp), contentAlignment = Alignment.CenterStart) {
            if (checked) Glyph("check", 16.dp, RemotePalette.blue, 2.2f)
        }
        BasicText(
            label,
            modifier = Modifier.weight(1f),
            style = TextStyle(fontSize = 14.sp, color = Color.White),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        end?.let {
            BasicText(
                it,
                style = TextStyle(fontSize = 12.5.sp, color = Color.White.copy(alpha = 0.55f)),
            )
        }
    }
}

@Composable
private fun PopIconRow(icon: String, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(9.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Glyph(icon, 18.dp, Color.White, 1.7f)
        BasicText(label, style = TextStyle(fontSize = 14.sp, color = Color.White))
    }
}

@Composable
private fun PopSeparator() {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 6.dp)
            .height(1.dp)
            .background(Color.White.copy(alpha = 0.07f)),
    )
}

/** 桌面远控窗口：标题栏 + 画面 + 右下角性能数据 + 控制中心。 */
@Composable
fun DesktopRemoteWindow(
    state: RemoteSessionState,
    ui: RemoteControlCenterState,
    onExit: () -> Unit,
    onMinimize: () -> Unit,
    onToast: (String) -> Unit,
    modifier: Modifier = Modifier,
    guideTargets: GuideTargets? = null,
) {
    Box(
        modifier = modifier.fillMaxSize().background(Color.Black),
    ) {
        Column(Modifier.fillMaxSize()) {
            DesktopRemoteTitleBar(
                state = state,
                controlCenterOpen = ui.expanded,
                onToggleControlCenter = {
                    ui.expanded = !ui.expanded
                    if (!ui.expanded) ui.section = null
                },
                onExit = onExit,
                onMinimize = onMinimize,
                guideTargets = guideTargets,
            )
            Box(Modifier.weight(1f).fillMaxWidth()) {
                RemoteDesktopStage(state = state, modifier = Modifier.fillMaxSize())
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 14.dp, bottom = 54.dp)
                        .then(
                            if (guideTargets != null) {
                                Modifier.guideTarget(guideTargets, GuideTargetIds.SESSION_STATS)
                            } else {
                                Modifier
                            },
                        ),
                ) {
                    RemotePerformanceStats(state = state)
                }
            }
        }
        RemoteControlCenter(
            state = state,
            ui = ui,
            onClose = {
                ui.expanded = false
                ui.section = null
            },
            onToast = onToast,
            onMinimize = onMinimize,
            onExit = onExit,
            onFullscreen = { onToast("已切换全屏") },
            onFileTransfer = { onToast("文件传输") },
            onWatchMode = { onToast("启用观看模式") },
            guideTargets = guideTargets,
        )
    }
}
