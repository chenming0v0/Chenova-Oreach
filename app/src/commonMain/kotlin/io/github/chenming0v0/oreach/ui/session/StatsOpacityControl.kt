// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

@Composable
internal fun StatsOpacityControl(state: RemoteSessionState, inControlCenter: Boolean) {
    val percent = state.statsOpacityPercent(compact = !inControlCenter)
    val label = "FPS 统计不透明度"
    val text = if (inControlCenter) OreachTheme.colors.onSurface else Color.White
    val muted = if (inControlCenter) OreachTheme.colors.controlMenuSecondary else RemotePalette.white70
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth()) {
            BasicText(label, Modifier.weight(1f), style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 14.sp, color = text))
            BasicText("$percent%", style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.sp, color = muted))
        }
        RemoteSessionSlider(
            value = percent.toFloat(), onValueChange = state::previewStatsOpacity,
            onValueChangeFinished = state::finishStatsOpacity, inControlCenter = inControlCenter,
            label = label, valueLabel = "$percent%", adjustWithKey = { (percent + it * 5).toFloat() },
        )
    }
}
