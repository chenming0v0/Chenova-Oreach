// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 有限候选目录与网络预算策略，实际可用性仍由本次双方能力决定。 */
object StreamConfigurationPolicy {
    const val autoQuality = "自动"
    val framesPerSecond = listOf(30, 60, 90, 120, 144)
    val modes = framesPerSecond.map { StreamMode(1280, 720, it) }
    val qualityPresets = linkedMapOf("高清" to 8000, "超清" to 14000, "原画" to 30000)
    val qualityNames = listOf(autoQuality) + qualityPresets.keys
    const val minBitrateKbps = 2000
    const val maxBitrateKbps = 500000
    val bitrateRangeMbps = minBitrateKbps / 1000..maxBitrateKbps / 1000
    val bitrateRangeMessage = "网络码率须为 ${bitrateRangeMbps.first}–${bitrateRangeMbps.last} Mbps"

    /**
     * 上游 Moonlight 的 `getDefaultBitrate`：宽 × 高 × fps × 0.1，单位 bps。
     * 自动档随帧率变化，120 帧 720p 为 11059 kbps，而不是固定 8000。
     */
    fun defaultBitrateKbps(mode: StreamMode): Int = mode.width * mode.height * mode.fps / 10_000

    fun bitrateKbps(name: String, mode: StreamMode): Int? =
        if (name == autoQuality) defaultBitrateKbps(mode) else qualityPresets[name]

    fun validate(value: StreamPreference): String? = when {
        value.revision < 0 -> "配置版本无效"
        value.mode !in modes -> "当前仅支持 720p 的候选帧率"
        value.bitrateKbps !in minBitrateKbps..maxBitrateKbps -> bitrateRangeMessage
        value.qualityPreset != null && bitrateKbps(value.qualityPreset, value.mode) != value.bitrateKbps -> "画质预设与网络码率不一致"
        else -> null
    }

    fun validateForStart(value: StreamPreference, capability: StreamConfigurationCapability): String? =
        validate(value) ?: when {
            !capability.canConfigureNextStart -> capability.reason
            value.bitrateKbps !in capability.minBitrateKbps..capability.maxBitrateKbps -> "网络码率超出当前平台范围"
            !capability.supports(value.mode) -> "双方尚未确认 ${value.width}×${value.height}@${value.fps} 可用"
            else -> null
        }

    /** v1 的 codec、位深、音频和包长保持原合同；这里只序列化已选请求。 */
    fun options(value: StreamPreference, audioEnabled: Boolean): String {
        require(validate(value) == null) { validate(value).orEmpty() }
        return buildJsonObject {
            put("width", value.width); put("height", value.height); put("fps", value.fps)
            put("bitrate_kbps", value.bitrateKbps); put("codec", "h264"); put("bit_depth", 8)
            put("hdr", false); put("audio", if (audioEnabled) "stereo" else "muted"); put("packet_size", 1024)
        }.toString()
    }
}
