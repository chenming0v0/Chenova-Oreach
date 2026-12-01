// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import io.github.chenming0v0.oreach.domain.*

internal data class RemoteStreamChoice<T>(val value: T, val enabled: Boolean, val reason: String?)

internal fun remoteNextFpsChoices(state: StreamConfigurationState, available: Boolean) =
    StreamConfigurationPolicy.framesPerSecond.map { fps ->
        val reason = if (!available) "当前平台不可用" else
            StreamConfigurationPolicy.validateForStart(state.nextPreference.copy(fps = fps), state.capability)
        RemoteStreamChoice(fps, reason == null, reason)
    }

internal fun remoteNextQualityChoices(state: StreamConfigurationState, available: Boolean) =
    StreamConfigurationPolicy.qualityPresets.map { (name, bitrate) ->
        val reason = if (!available) "当前平台不可用" else StreamConfigurationPolicy.validateForStart(
            state.nextPreference.copy(bitrateKbps = bitrate, qualityPreset = name), state.capability)
        RemoteStreamChoice(name, reason == null, reason)
    }

internal val RemoteSessionInfo.nextStreamLabel: String?
    get() = streamConfiguration?.nextPreference?.let { "下次 ${it.fps} 帧 · ${it.bitrateKbps / 1000} Mbps" }

internal fun RemoteSessionState.saveNextFps(fps: Int) {
    info.streamConfiguration?.nextPreference?.let { saveNextStream(it.copy(fps = fps)) }
}
internal fun RemoteSessionState.saveNextQuality(name: String) {
    val bitrate = StreamConfigurationPolicy.qualityPresets[name] ?: return
    info.streamConfiguration?.nextPreference?.let { saveNextStream(it.copy(bitrateKbps = bitrate, qualityPreset = name)) }
}
internal fun RemoteSessionState.saveNextBitrate(mbps: Int) {
    if (mbps !in 2..20) return unavailable("码率须为 2–20 Mbps")
    info.streamConfiguration?.nextPreference?.let { saveNextStream(it.copy(bitrateKbps = mbps * 1000, qualityPreset = null)) }
}
