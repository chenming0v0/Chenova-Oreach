// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 有限候选目录与网络预算策略，实际可用性仍由本次双方能力决定。 */
object StreamConfigurationPolicy {
    const val autoQuality = "自动"
    val supportedCodecs = setOf("h264", "hevc", "av1")
    val codecPriority = listOf("av1", "hevc", "h264")
    val framesPerSecond = listOf(30, 60, 90, 120, 144)
    fun modesFor(size: StreamResolution) = framesPerSecond.map { StreamMode(size.width, size.height, it) }
    val modes = modesFor(StreamResolution.compatibility)

    /** Returns one codec jointly supported for this exact mode, preferring AV1 then HEVC then H264. */
    fun selectCodec(mode: StreamMode, capability: StreamConfigurationCapability, preferredCodec: String? = null): String? {
        val order = (listOfNotNull(preferredCodec) + codecPriority).distinct()
        return order.firstOrNull { it in supportedCodecs && capability.supports(mode, it) }
    }

    fun resolve(preference: StreamPreference, display: StreamResolution?, capability: StreamConfigurationCapability): StreamPreference {
        val native = preference.atResolution(display?.takeIf { it.valid } ?: StreamResolution.compatibility)
        selectCodec(native.mode, capability, preference.codec)?.let { return native.copy(codec = it) }
        val compatibility = preference.atResolution(StreamResolution.compatibility)
        selectCodec(compatibility.mode, capability, preference.codec)?.let { return compatibility.copy(codec = it) }
        return native.copy(codec = null)
    }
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
    fun defaultBitrateKbps(mode: StreamMode): Int = (mode.width.toLong() * mode.height * mode.fps / 10_000)
        .coerceIn(minBitrateKbps.toLong(), maxBitrateKbps.toLong()).toInt()

    fun bitrateKbps(name: String, mode: StreamMode): Int? =
        if (name == autoQuality) defaultBitrateKbps(mode) else qualityPresets[name]

    fun validate(value: StreamPreference): String? = when {
        value.revision < 0 -> "配置版本无效"
        !StreamResolution(value.width, value.height).valid -> "串流尺寸超出支持范围"
        value.fps !in framesPerSecond -> "当前不支持该帧率"
        value.bitrateKbps !in minBitrateKbps..maxBitrateKbps -> bitrateRangeMessage
        value.codec != null && value.codec !in supportedCodecs -> "不支持该视频编码格式"
        value.qualityPreset != null && bitrateKbps(value.qualityPreset, value.mode) != value.bitrateKbps -> "画质预设与网络码率不一致"
        else -> null
    }

    /** 尚无 offer 时允许保存本机偏好，实际启动仍必须通过双方能力校验。 */
    fun validatePreference(value: StreamPreference, capability: StreamConfigurationCapability): String? =
        validate(value) ?: when {
            !capability.canConfigureNextStart -> capability.reason
            value.bitrateKbps !in capability.minBitrateKbps..capability.maxBitrateKbps -> "网络码率超出当前平台范围"
            capability.modes.isNotEmpty() && !(value.codec?.let { capability.supports(value.mode, it) } ?: capability.supports(value.mode)) -> unsupportedMode(value)
            else -> null
        }

    fun validateForStart(value: StreamPreference, capability: StreamConfigurationCapability): String? =
        validatePreference(value, capability) ?: when {
            capability.modes.isEmpty() -> unsupportedMode(value)
            selectCodec(value.mode, capability, value.codec) == null -> unsupportedCodec(value)
            else -> null
        }

    private fun unsupportedMode(value: StreamPreference) = "双方尚未确认 ${value.width}×${value.height}@${value.fps} 可用"
    private fun unsupportedCodec(value: StreamPreference) = "双方尚未确认 ${value.width}×${value.height}@${value.fps} 的可用编码格式"

    /** v1 request stays unchanged; null codec preserves the legacy H264 default for direct callers. */
    fun options(value: StreamPreference, audioEnabled: Boolean): String {
        require(validate(value) == null) { validate(value).orEmpty() }
        val codec = value.codec ?: "h264"
        return buildJsonObject {
            put("width", value.width); put("height", value.height); put("fps", value.fps)
            put("bitrate_kbps", value.bitrateKbps); put("codec", codec); put("bit_depth", 8)
            put("hdr", false); put("audio", if (audioEnabled) "stereo" else "muted"); put("packet_size", 1024)
        }.toString()
    }
}
