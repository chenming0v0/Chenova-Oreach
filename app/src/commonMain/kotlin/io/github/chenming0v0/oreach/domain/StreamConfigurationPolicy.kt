// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 有限候选目录与视频编码目标策略，实际可用性仍由本次双方能力决定。 */
object StreamConfigurationPolicy {
    const val autoQuality = "自动"
    val framesPerSecond = listOf(30, 60, 90, 120, 144)
    fun modesFor(size: StreamResolution) = framesPerSecond.map { StreamMode(size.width, size.height, it) }
    val modes = modesFor(StreamResolution.compatibility)

    fun resolve(preference: StreamPreference, display: StreamResolution?, capability: StreamConfigurationCapability): StreamPreference {
        val native = preference.atResolution(display?.takeIf { it.valid } ?: StreamResolution.compatibility)
        if (capability.supports(native.mode)) return native
        val compatibility = preference.atResolution(StreamResolution.compatibility)
        return if (capability.supports(compatibility.mode)) compatibility else native
    }
    val qualityPresets = linkedMapOf("高清" to 8000, "超清" to 14000, "原画" to 30000)
    val qualityNames = listOf(autoQuality) + qualityPresets.keys
    const val minBitrateKbps = 2000
    const val maxBitrateKbps = 500000
    val bitrateRangeMbps = minBitrateKbps / 1000..maxBitrateKbps / 1000
    val bitrateRangeMessage = "视频目标码率须为 ${bitrateRangeMbps.first}–${bitrateRangeMbps.last} Mbps"

    /**
     * 上游 Moonlight 的 `getDefaultBitrate`：宽 × 高 × fps × 0.1，单位 bps。
     * 自动档随帧率变化，120 帧 720p 为 11059 kbps，而不是固定 8000。
     */
    fun defaultBitrateKbps(mode: StreamMode): Int = (mode.width.toLong() * mode.height * mode.fps / 10_000)
        .coerceIn(minBitrateKbps.toLong(), maxBitrateKbps.toLong()).toInt()

    fun bitrateKbps(name: String, mode: StreamMode): Int? =
        if (name == autoQuality) defaultBitrateKbps(mode) else qualityPresets[name]

    fun validate(value: StreamPreference): String? = when {
        value.revision < 0 -> "配置版本无效"
        !StreamResolution(value.width, value.height).valid -> "串流尺寸超出支持范围"
        value.fps !in framesPerSecond -> "当前不支持该帧率"
        value.bitrateKbps !in minBitrateKbps..maxBitrateKbps -> bitrateRangeMessage
        value.qualityPreset != null && bitrateKbps(value.qualityPreset, value.mode) != value.bitrateKbps -> "画质预设与视频目标码率不一致"
        else -> null
    }

    /** 尚无 offer 时允许保存本机偏好，实际启动仍必须通过双方能力校验。 */
    fun validatePreference(value: StreamPreference, capability: StreamConfigurationCapability): String? =
        validate(value) ?: when {
            !capability.canConfigureNextStart -> capability.reason
            value.bitrateKbps !in capability.minBitrateKbps..capability.maxBitrateKbps -> "视频目标码率超出当前平台范围"
            capability.modes.isNotEmpty() && !capability.supports(value.mode) -> unsupportedMode(value)
            else -> null
        }

    fun validateForStart(value: StreamPreference, capability: StreamConfigurationCapability): String? =
        validatePreference(value, capability) ?: if (capability.modes.isEmpty()) unsupportedMode(value) else null

    private fun unsupportedMode(value: StreamPreference) = "双方尚未确认 ${value.width}×${value.height}@${value.fps} 可用"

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
