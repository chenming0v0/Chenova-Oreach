// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 有限候选目录与网络预算策略，实际可用性仍由本次双方能力决定。 */
object StreamConfigurationPolicy {
    val framesPerSecond = listOf(30, 60, 90, 120, 144)
    val modes = framesPerSecond.map { StreamMode(1280, 720, it) }
    val qualityPresets = linkedMapOf("自动" to 8000, "高清" to 8000, "超清" to 14000, "原画" to 30000)
    const val minBitrateKbps = 2000
    const val maxBitrateKbps = 20000

    fun validate(value: StreamPreference): String? = when {
        value.revision < 0 -> "配置版本无效"
        value.mode !in modes -> "当前仅支持 720p 的候选帧率"
        value.bitrateKbps !in minBitrateKbps..maxBitrateKbps -> "网络码率须为 2–20 Mbps"
        value.qualityPreset != null && qualityPresets[value.qualityPreset] != value.bitrateKbps -> "画质预设与网络码率不一致"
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
