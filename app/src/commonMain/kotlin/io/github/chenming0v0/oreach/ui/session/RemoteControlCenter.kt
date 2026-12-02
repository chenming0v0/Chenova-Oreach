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
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.domain.StreamConfigurationPolicy
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.guide.GuideTargets
import io.github.chenming0v0.oreach.ui.guide.guideTarget
import io.github.chenming0v0.oreach.ui.keymap.KeymapState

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
                    ui = ui,
                    onToast = onToast,
                    input = input,
                    keymap = keymap,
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
                ControlSection.QUALITY -> state.info.nextStreamLabel ?: state.info.qualityLabel
                ControlSection.WINDOW -> state.info.viewMode
                ControlSection.SOUND -> state.runtime.volumePercent?.let { "$it%" } ?: "未提供"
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
            enabled = state.actions.setFullscreen != null,
            end = "Ctrl+Alt+F",
            onClick = onFullscreen,
        )
        ControlMenuRow(
            icon = "min",
            label = "最小化到后台",
            enabled = state.actions.minimize != null,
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
    enabled: Boolean = true,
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
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Glyph(icon, 18.dp, if (danger) RemotePalette.red else Color.White, 1.7f)
        BasicText(
            if (enabled) label else "$label · 不可用",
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
    ui: RemoteControlCenterState,
    onToast: (String) -> Unit,
    input: RemoteInputController?,
    keymap: KeymapState?,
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
                state = state,
                ui = ui,
                onToast = onToast,
                input = input,
                keymap = keymap,
            )
        }
    }
}

@Composable
private fun RouteSubmenu(state: RemoteSessionState, onToast: (String) -> Unit) {
    val lines = state.info.lines
    if (lines.isEmpty()) {
        BasicText(
            "这次经 ${state.info.path.name}（${state.info.path.label}）连接，暂无可选线路",
            modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 10.dp),
            style = TextStyle(fontSize = 13.sp, lineHeight = 20.sp, color = Color.White.copy(alpha = 0.55f)),
        )
        return
    }
    BasicText(
        "当前${state.info.path.label}，选择用于下次连接，当前线路保持不变",
        modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 4.dp),
        style = TextStyle(fontSize = 12.sp, color = Color.White.copy(alpha = 0.55f)),
    )
    lines.forEach { line ->
        PopCheckRow(
            label = line.name,
            end = line.measurementText,
            checked = state.info.lineId == line.id,
            enabled = line.ok && !line.offline && state.actions.selectNextLine != null,
        ) {
            val message = state.switchLine(line)
            if (message != null) onToast(message)
        }
    }
}

@Composable
private fun QualitySubmenu(state: RemoteSessionState) {
    if (state.info.streamConfiguration != null) { NextQualitySubmenu(state); return }
    BasicText("以下为配置值，实时数据见画面统计", style = TextStyle(fontSize = 12.sp, color = RemotePalette.white55))
    val presets = listOf("自动（高清）", "原画", "超清", "高清")
    val custom = state.info.qualityMode == RemoteQualityMode.CUSTOM
    presets.forEach { quality ->
        PopCheckRow(
            label = quality,
            checked = !custom && state.info.quality == quality,
            onClick = { state.setQuality(quality) }, enabled = state.actions.setQuality != null,
        )
    }
    PopCheckRow(
        label = "自定义码率",
        end = state.info.bitrateMbps?.let { "$it Mbps" } ?: "未提供配置",
        checked = custom,
        onClick = { state.setBitrate(state.info.bitrateMbps ?: 2) }, enabled = state.actions.setBitrate != null,
    )
    Box(Modifier.padding(start = 36.dp, end = 10.dp, bottom = 10.dp)) {
        OreachSlider(
            value = remoteBitratePosition((state.info.bitrateMbps ?: 2).toFloat()),
            onValueChange = { state.setBitrate(remoteBitrateFromPosition(it)) },
            modifier = Modifier.fillMaxWidth(),
            valueRange = 0f..100f, enabled = state.actions.setBitrate != null,
        )
    }
    PopSeparator()
    StreamConfigurationPolicy.framesPerSecond.asReversed().forEach { fps ->
        PopCheckRow(
            label = "$fps 帧",
            checked = state.info.fps == fps,
            onClick = { state.setFps(fps) }, enabled = state.actions.setFps != null,
        )
    }
}

@Composable
private fun NextQualitySubmenu(state: RemoteSessionState) {
    val config = state.info.streamConfiguration ?: return
    val available = state.actions.saveNextStream != null
    NextStreamHint(state)
    remoteNextQualityChoices(config, available).forEach { quality ->
        PopCheckRow(label = quality.value, checked = config.nextPreference.qualityPreset == quality.value,
            end = if (quality.enabled) null else "不可用", enabled = quality.enabled,
            onClick = { state.saveNextQuality(quality.value) })
    }
    BasicText("原画需要 30 Mbps，超出当前 20 Mbps 上限", style = TextStyle(fontSize = 11.sp, color = RemotePalette.white55))
    Box(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp)) { NextStreamBitrate(state) }
    PopSeparator()
    remoteNextFpsChoices(config, available).asReversed().forEach { fps ->
        PopCheckRow(label = "${fps.value} 帧", checked = config.nextPreference.fps == fps.value,
            end = if (fps.enabled) null else "未确认", enabled = fps.enabled,
            onClick = { state.saveNextFps(fps.value) })
    }
    CurrentStreamControls(state)
}

@Composable
private fun WindowSubmenu(state: RemoteSessionState) {
    listOf("自适应", "实际大小 1:1", "小窗模式").forEach { mode ->
        PopCheckRow(
            label = mode,
            checked = state.info.viewMode == mode,
            onClick = { if (mode == "小窗模式") state.requestPip() else state.setViewMode(mode) },
            enabled = if (mode == "小窗模式") state.actions.enterPip != null else state.actions.setViewMode != null,
        )
    }
}

@Composable
private fun SoundSubmenu(state: RemoteSessionState) {
    if (state.actions.setVolume == null) CapabilityHint("音量")
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Glyph("volume", 16.dp, Color.White, 1.7f)
        BasicText("音量", style = TextStyle(fontSize = 14.sp, color = Color.White))
        Spacer(Modifier.weight(1f))
        BasicText(
            state.runtime.volumePercent?.let { "$it%" } ?: "未提供",
            style = TextStyle(fontSize = 12.5.sp, color = Color.White.copy(alpha = 0.55f)),
        )
    }
    Box(Modifier.padding(horizontal = 10.dp)) {
        OreachSlider(
            value = state.volume,
            onValueChange = { state.setVolume(it.toInt()) }, enabled = state.actions.setVolume != null,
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
) {
    PopIconRow(icon = "folder", label = "文件传输", enabled = false, onClick = {})
    PopIconRow(icon = "play", label = if (state.watchOnly) "恢复控制" else "启用观看模式",
        enabled = state.actions.setInputEnabled != null, onClick = state::toggleWatch)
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
    enabled: Boolean = true,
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
                enabled = enabled,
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
            if (enabled) label else "$label · 不可用",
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
private fun PopIconRow(icon: String, label: String, enabled: Boolean = true, onClick: () -> Unit) {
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
        Glyph(icon, 18.dp, Color.White, 1.7f)
        BasicText(if (enabled) label else "$label · 不可用", style = TextStyle(fontSize = 14.sp, color = Color.White))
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
