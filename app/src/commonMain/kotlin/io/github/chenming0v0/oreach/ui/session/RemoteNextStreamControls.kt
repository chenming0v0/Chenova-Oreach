// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.domain.StreamConfigurationPolicy
import kotlin.math.roundToInt

@Composable
internal fun NextStreamHint(state: RemoteSessionState) {
    BasicText("保存用于下次连接，实时帧率见画面统计", style = TextStyle(fontSize = 12.sp, color = RemotePalette.white55))
    val config = state.info.streamConfiguration ?: return
    if (!config.capability.canConfigureNextStart || config.capability.modes.isEmpty()) {
        BasicText(config.capability.reason, style = TextStyle(fontSize = 12.sp, color = RemotePalette.white55))
    }
}

@Composable
internal fun PhoneNextStreamControls(state: RemoteSessionState) {
    val config = state.info.streamConfiguration ?: return
    val available = state.actions.saveNextStream != null
    val fps = remoteNextFpsChoices(config, available)
    val quality = remoteNextQualityChoices(config, available)
    RemoteSectionTitle("帧率与画面 · 下次连接")
    NextStreamHint(state)
    Spacer(Modifier.height(10.dp))
    OreachSegmented(
        options = fps.map { SegmentOption("${it.value} 帧", enabled = it.enabled) },
        selectedIndex = fps.indexOfFirst { it.value == config.nextPreference.fps },
        enabled = available, onSelect = { state.saveNextFps(fps[it].value) }, modifier = Modifier.fillMaxWidth(),
    )
    BasicText("未启用的帧率尚未通过双方能力检查", style = TextStyle(fontSize = 11.sp, color = RemotePalette.white55))
    Spacer(Modifier.height(10.dp))
    OreachSegmented(
        options = listOf(SegmentOption("预设画质"), SegmentOption("自定义码率")),
        selectedIndex = if (state.qualityEditor == RemoteQualityMode.PRESET) 0 else 1,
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
            enabled = available, onSelect = { state.saveNextQuality(quality[it].value) },
            modifier = Modifier.fillMaxWidth(), tall = true,
        )
        BasicText("原画需要 30 Mbps，超出当前 20 Mbps 上限", style = TextStyle(fontSize = 11.sp, color = RemotePalette.white55))
    } else NextStreamBitrate(state)
    CurrentStreamControls(state)
}

@Composable
internal fun NextStreamBitrate(state: RemoteSessionState) {
    val config = state.info.streamConfiguration ?: return
    val minimum = (maxOf(config.capability.minBitrateKbps, StreamConfigurationPolicy.minBitrateKbps) + 999) / 1000
    val maximum = minOf(config.capability.maxBitrateKbps, StreamConfigurationPolicy.maxBitrateKbps) / 1000
    val available = state.actions.saveNextStream != null && minimum < maximum && config.capability.supports(config.nextPreference.mode)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BasicText("下次连接码率：${config.nextPreference.bitrateKbps / 1000} Mbps", style = TextStyle(fontSize = 12.sp, color = RemotePalette.white55))
        OreachSlider(value = config.nextPreference.bitrateKbps / 1000f,
            onValueChange = { state.saveNextBitrate(it.roundToInt()) }, modifier = Modifier.fillMaxWidth(),
            valueRange = minimum.toFloat()..maxOf(minimum + 1, maximum).toFloat(), enabled = available)
    }
}
