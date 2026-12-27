// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import io.github.chenming0v0.oreach.domain.*

internal data class RemoteStreamChoice<T>(val value: T, val enabled: Boolean, val reason: String?)

internal fun remoteNextFpsChoices(state: StreamConfigurationState, available: Boolean) =
    StreamConfigurationPolicy.framesPerSecond.map { fps ->
        val reason = if (!available) "当前平台不可用" else
            StreamConfigurationPolicy.validatePreference(state.nextPreference.withFps(fps), state.capability)
        RemoteStreamChoice(fps, reason == null, reason)
    }

internal fun remoteNextQualityChoices(state: StreamConfigurationState, available: Boolean) =
    StreamConfigurationPolicy.qualityNames.mapNotNull { name ->
        val mode = state.nextPreference.mode
        val bitrate = StreamConfigurationPolicy.bitrateKbps(name, mode) ?: return@mapNotNull null
        val reason = if (!available) "当前平台不可用" else StreamConfigurationPolicy.validatePreference(
            state.nextPreference.copy(bitrateKbps = bitrate, qualityPreset = name), state.capability)
        RemoteStreamChoice(name, reason == null, reason)
    }

internal val RemoteSessionInfo.nextStreamLabel: String?
    get() = streamConfiguration?.nextPreference?.let { "目标 ${it.fps} 帧 · ${it.bitrateKbps / 1000} Mbps" }

internal fun RemoteSessionState.saveNextFps(fps: Int) {
    info.streamConfiguration?.nextPreference?.let { saveNextStream(it.withFps(fps)) }
}
internal fun RemoteSessionState.saveNextQuality(name: String) {
    val preference = info.streamConfiguration?.nextPreference ?: return
    val bitrate = StreamConfigurationPolicy.bitrateKbps(name, preference.mode) ?: return
    saveNextStream(preference.copy(bitrateKbps = bitrate, qualityPreset = name))
}
internal fun RemoteSessionState.saveNextBitrate(mbps: Int) {
    if (mbps !in StreamConfigurationPolicy.bitrateRangeMbps) return unavailable(StreamConfigurationPolicy.bitrateRangeMessage)
    info.streamConfiguration?.nextPreference?.let { saveNextStream(it.copy(bitrateKbps = mbps * 1000, qualityPreset = null)) }
}
