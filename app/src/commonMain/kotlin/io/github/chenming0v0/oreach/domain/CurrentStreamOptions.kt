// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

/** 独立v2引用的完整v1选项值；不修改v1 DTO、解析器或Schema。 */
data class CurrentStreamOptions(
    val width: Int, val height: Int, val fps: Int, val bitrateKbps: UInt,
    val codec: String, val bitDepth: Int, val hdr: Boolean, val audio: String, val packetSize: Int,
) {
    init {
        require(width in 1..32767 && height in 1..32767 && fps in 1..240 && bitrateKbps > 0u)
        require(codec in setOf("h264", "hevc", "av1") && bitDepth in setOf(8, 10))
        require(!hdr || bitDepth == 10)
        require(codec != "h264" || (bitDepth == 8 && !hdr))
        require(audio in setOf("muted", "stereo", "surround51", "surround71"))
        require(packetSize in 256..1024 && packetSize % 16 == 0)
    }

    internal fun matches(value: StreamPreference): Boolean = width == value.width && height == value.height &&
        fps == value.fps && bitrateKbps.toULong() == value.bitrateKbps.toULong() &&
        (value.codec == null || value.codec == codec)

    internal fun changed(value: StreamPreference): CurrentStreamOptions? {
        if (StreamConfigurationPolicy.validate(value) != null ||
            (value.codec != null && value.codec != codec) || bitDepth != 8 || hdr) return null
        return copy(width = value.width, height = value.height, fps = value.fps, bitrateKbps = value.bitrateKbps.toUInt())
    }

    companion object {
        fun parse(raw: String): CurrentStreamOptions = CurrentStreamStatusJson.options(CurrentStreamJson.objectValue(raw))
    }
}
