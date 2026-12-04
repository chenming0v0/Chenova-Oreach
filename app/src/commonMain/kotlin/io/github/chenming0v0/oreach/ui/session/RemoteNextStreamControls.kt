// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.domain.StreamConfigurationPolicy
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

@Composable
internal fun NextStreamHint(state: RemoteSessionState, muted: Color = RemotePalette.white55) {
    BasicText("保存用于下次连接，实时帧率见画面统计", style = TextStyle(fontSize = 12.sp, color = muted))
    val config = state.info.streamConfiguration ?: return
    if (!config.capability.canConfigureNextStart || config.capability.modes.isEmpty()) {
        BasicText(config.capability.reason, style = TextStyle(fontSize = 12.sp, color = muted))
    }
}

@Composable
internal fun PhoneNextStreamControls(state: RemoteSessionState) {
    val config = state.info.streamConfiguration ?: return
    val available = state.actions.saveNextStream != null
    val canSelect = state.nextBitrateDraft == null
    val fps = remoteNextFpsChoices(config, available)
    val quality = remoteNextQualityChoices(config, available)
    RemoteSectionTitle("帧率与画面 · 下次连接")
    NextStreamHint(state)
    Spacer(Modifier.height(10.dp))
    OreachSegmented(
        options = fps.map { SegmentOption("${it.value} 帧", enabled = it.enabled) },
        selectedIndex = fps.indexOfFirst { it.value == config.nextPreference.fps },
        enabled = available && canSelect, onSelect = { state.saveNextFps(fps[it].value) }, modifier = Modifier.fillMaxWidth(),
    )
    BasicText("未启用的帧率尚未通过双方能力检查", style = TextStyle(fontSize = 11.sp, color = RemotePalette.white55))
    Spacer(Modifier.height(10.dp))
    OreachSegmented(
        options = listOf(SegmentOption("预设画质"), SegmentOption("自定义码率")),
        selectedIndex = if (state.qualityEditor == RemoteQualityMode.PRESET) 0 else 1,
        enabled = canSelect,
        onSelect = { state.setQualityMode(if (it == 0) RemoteQualityMode.PRESET else RemoteQualityMode.CUSTOM) },
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(10.dp))
    if (state.qualityEditor == RemoteQualityMode.PRESET) {
        OreachSegmented(
            options = quality.map { SegmentOption(it.value,
                if (it.enabled)
                    "${(StreamConfigurationPolicy.bitrateKbps(it.value, config.nextPreference.mode) ?: 0) / 1000}M"
                else "不可用", it.enabled) },
            selectedIndex = quality.indexOfFirst { it.value == config.nextPreference.qualityPreset },
            enabled = available && canSelect, onSelect = { state.saveNextQuality(quality[it].value) },
            modifier = Modifier.fillMaxWidth(), tall = true,
        )
        BasicText("原画需要 30 Mbps，超出当前 20 Mbps 上限", style = TextStyle(fontSize = 11.sp, color = RemotePalette.white55))
    } else NextStreamBitrate(state)
    val estimate = state.nextBitrateDraft ?: config.nextPreference
    val megabytes = (estimate.bitrateKbps * 60 / 8000f).roundToInt()
    BasicText("${if (state.nextBitrateDraft == null) "按下次连接配置" else "按下次连接草稿"}估算约 $megabytes MB/分钟",
        Modifier.padding(top = 8.dp), style = TextStyle(fontSize = 11.5.sp, color = RemotePalette.white55))
    CurrentStreamControls(state)
}

@Composable
internal fun NextStreamBitrate(
    state: RemoteSessionState,
    muted: Color = RemotePalette.white55,
    inControlCenter: Boolean = false,
    onRejected: (String) -> Unit = {},
) {
    val config = state.info.streamConfiguration ?: return
    val minimum = ((maxOf(config.capability.minBitrateKbps, StreamConfigurationPolicy.minBitrateKbps) + 999) / 1000).coerceAtLeast(1)
    val maximum = minOf(config.capability.maxBitrateKbps, StreamConfigurationPolicy.maxBitrateKbps) / 1000
    val available = state.actions.saveNextStream != null && minimum < maximum && config.capability.supports(config.nextPreference.mode)
    val displayed = state.nextBitrateDraft ?: config.nextPreference
    val ratio = maxOf(minimum + 1, maximum).toFloat() / minimum
    fun position(mbps: Float): Float = (ln(mbps.coerceAtLeast(minimum.toFloat()) / minimum) / ln(ratio)).coerceIn(0f, 1f)
    val bitrate = displayed.bitrateKbps / 1000f
    val valueLabel = "${displayed.bitrateKbps / 1000} Mbps"
    val status = when {
        state.nextBitrateSaving -> "（保存中）"
        state.nextBitrateDragging -> "（草稿）"
        else -> ""
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BasicText("下次连接码率$status：$valueLabel", style = TextStyle(fontSize = 12.sp, color = muted))
        RemoteSessionSlider(
            value = position(bitrate), valueRange = 0f..1f, enabled = available && !state.nextBitrateSaving,
            inControlCenter = inControlCenter, label = "下次连接码率", valueLabel = "$valueLabel$status",
            adjustWithKey = { direction -> position(bitrate + direction) },
            onValueChange = { progress -> state.editNextBitrate((minimum * ratio.pow(progress)).roundToInt() * 1000) },
            onValueChangeFinished = { finished -> state.finishNextBitrate(finished)?.let(onRejected) },
        )
    }
}
