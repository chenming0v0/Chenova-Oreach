// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.domain.*

@Composable
internal fun CurrentStreamControls(state: RemoteSessionState, text: Color = RemotePalette.white, muted: Color = RemotePalette.white55) {
    val config = state.info.streamConfiguration ?: return
    val change = config.currentChange
    if (state.actions.changeCurrentStream == null && change == null) return
    val enabled = state.nextBitrateDraft == null && state.actions.changeCurrentStream != null && !config.currentStreamRetired && change?.pending != true
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val retry = config.currentStream?.options?.matches(config.nextPreference) == false && enabled
        if (retry) BasicText("应用已保存的画质", Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button) {
            state.applyCurrentStream()
        }.padding(vertical = 10.dp), style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.sp,
            color = if (enabled) text else muted))
        currentStreamLabel(config)?.let {
            BasicText(it, style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.sp, color = muted))
        }
    }
}

internal fun currentStreamLabel(state: StreamConfigurationState): String? {
    val change = state.currentChange ?: return null
    change.localFailure?.let { return it }
    val status = change.status ?: return "正在准备当前流切换"
    return when (status.outcome) {
        CurrentStreamOutcome.Pending -> when (status.phase) {
            CurrentStreamPhase.Validating, CurrentStreamPhase.Preparing -> "正在核验双方切换能力"
            CurrentStreamPhase.PeerPrepared, CurrentStreamPhase.Draining -> "正在释放旧流输入与解码资源"
            CurrentStreamPhase.Committing, CurrentStreamPhase.Starting -> "正在启动新的媒体流"
            else -> "正在等待实际参数与新画面回执"
        }
        CurrentStreamOutcome.Applied -> "当前流配置已应用，实测帧率见画面统计"
        CurrentStreamOutcome.Unsupported, CurrentStreamOutcome.Rejected, CurrentStreamOutcome.Failed -> status.error?.detail
        CurrentStreamOutcome.Stopped -> "当前媒体流已停止"
        CurrentStreamOutcome.Idle -> null
    }
}
