// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.chenming0v0.oreach.domain.*

/** 每个授权页面只跟踪尚待应用的最后一次保存。切换期间的新选择等前一笔返回。 */
internal class RemoteStreamEdits {
    var revision by mutableStateOf<Long?>(null)
        private set
    var applying by mutableStateOf(false)
        private set

    private var triedBeforeFirstFrame: Long? = null

    fun saved(value: Long) { revision = maxOf(value, revision ?: value) }

    suspend fun applyWhenReady(media: MediaUiState, apply: suspend (MediaTarget, StreamPreference) -> Unit) {
        val pending = revision ?: return
        val target = media.target ?: return
        val config = media.streamConfiguration
        if (applying || media.stopping || config.currentStreamRetired || config.currentChange?.pending == true) return
        val selected = config.nextPreference
        if (selected.revision < pending) return
        if (!media.canPresent) {
            val bitrate = config.waitingBitrate?.bitrateKbps ?: config.startOptions?.bitrateKbps?.toInt() ?: return
            if (config.phase != StreamConfigurationPhase.Submitted || media.phase != MediaPhase.WaitingForFrame || config.attempt?.target != target || triedBeforeFirstFrame == pending ||
                selected.revision != pending || selected.bitrateKbps == bitrate) return
            triedBeforeFirstFrame = pending
            applying = true
            try { apply(target, selected) } finally { applying = false }
            return
        }
        val stream = config.currentStream ?: return
        val options = stream.options ?: return
        if (stream.target != target) return
        revision = null
        if (selected.revision != pending || (options.matches(selected) && stream.qualityPreset == selected.qualityPreset)) return
        applying = true
        try { apply(target, selected) } finally { applying = false }
    }
}
