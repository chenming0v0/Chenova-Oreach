// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.StreamConfigurationPolicy
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import kotlin.math.roundToInt

@Composable
internal fun PreconnectStreamConfiguration(state: PreconnectStreamConfigurationState, phone: Boolean) {
    val c = OreachTheme.colors
    val type = OreachTheme.type
    val preference = state.preference
    val customBitrate = preference.qualityPreset == null
    var custom by remember(state, customBitrate) { mutableStateOf(customBitrate) }
    Column(Modifier.fillMaxWidth().padding(horizontal = if (phone) 12.dp else 22.dp)
        .padding(top = 18.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BasicText("视频格式", style = type.label.copy(color = c.onSurface))
        PreconnectChoices(state.codecChoices(), preference.codec, state.canEdit,
            { codec -> when (codec) { null -> "自动"; "av1" -> "AV1"; "hevc" -> "H.265"; else -> "H.264" } }, state::saveCodec)
        BasicText("自动依次尝试 AV1、H.265 和 H.264。连接前双方不支持所选格式时，会改用兼容格式。",
            style = type.caption.copy(color = c.onSurface2))
        BasicText("目标帧率", style = type.label.copy(color = c.onSurface))
        PreconnectChoices(state.fpsChoices(), preference.fps, state.canEdit, { "${it} 帧" }, state::saveFps)
        PreconnectChoices(listOf(PreconnectStreamChoice(false, null), PreconnectStreamChoice(true, null)),
            custom, !state.busy, { if (it) "自定义码率" else "预设画质" }, { custom = it })
        if (custom) key(preference.revision) { PreconnectBitrate(state, state.canEdit) }
        else PreconnectChoices(state.qualityChoices(), preference.qualityPreset, state.canEdit,
            { "$it\n${(StreamConfigurationPolicy.bitrateKbps(it, preference.mode) ?: 0) / 1000} Mbps" }, state::saveQuality)
        if (state.busy) BasicText("正在保存…", style = type.caption.copy(color = c.onSurface2))
        state.error?.let {
            BasicText(it, style = type.caption.copy(color = c.poor))
            PreconnectButton("重读当前设置", !state.busy, onClick = state::reload)
        }
    }
}

@Composable
private fun PreconnectBitrate(state: PreconnectStreamConfigurationState, enabled: Boolean) {
    val preference = state.preference
    var draft by remember { mutableStateOf(preference.bitrateKbps / 1000f) }
    val c = OreachTheme.colors
    val reason = state.reason(preference.copy(bitrateKbps = draft.roundToInt() * 1000, qualityPreset = null))
    BasicText("码率：${draft.roundToInt()} Mbps", style = OreachTheme.type.label.copy(color = c.onSurface))
    val range = StreamConfigurationPolicy.bitrateRangeMbps
    OreachSlider(draft, { draft = it }, valueRange = range.first.toFloat()..range.last.toFloat(), enabled = enabled,
        activeColor = c.primary, trackColor = c.surface3, label = "码率", valueLabel = "${draft.roundToInt()} Mbps",
        onValueChangeFinished = { committed ->
            val mbps = draft.roundToInt()
            draft = preference.bitrateKbps / 1000f
            if (committed) state.saveBitrate(mbps)
        })
    reason?.let { BasicText(it, style = OreachTheme.type.caption.copy(color = c.poor)) }
}

@Composable
private fun <T> PreconnectChoices(
    choices: List<PreconnectStreamChoice<T>>, value: T?, enabled: Boolean,
    label: (T) -> String, onSelect: (T) -> Unit,
) {
    val c = OreachTheme.colors
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surface3).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        choices.forEach { choice ->
            val isSelected = choice.value == value
            Box(Modifier.weight(1f).heightIn(min = 40.dp).clip(RoundedCornerShape(11.dp))
                .background(if (isSelected) c.primaryWeak else c.surface3)
                .semantics {
                    selected = isSelected
                    contentDescription = label(choice.value) + (choice.reason?.let { "，$it" } ?: "")
                }
                .clickable(enabled = enabled && choice.enabled, role = Role.RadioButton) { onSelect(choice.value) }
                .padding(horizontal = 2.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                BasicText(label(choice.value), style = OreachTheme.type.caption.copy(textAlign = TextAlign.Center,
                    color = if (!enabled || !choice.enabled) c.onSurface3 else if (isSelected) c.primary else c.onSurface))
            }
        }
    }
}

@Composable
private fun PreconnectButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    val c = OreachTheme.colors
    Box(Modifier.fillMaxWidth().heightIn(min = 42.dp).clip(RoundedCornerShape(14.dp)).background(c.surface3)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(10.dp), contentAlignment = Alignment.Center) {
        BasicText(text, style = OreachTheme.type.label.copy(color = if (enabled) c.primary else c.onSurface3, textAlign = TextAlign.Center))
    }
}
