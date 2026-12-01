// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

/** accepted来自RTSP配置接受；actual必须来自本轮实际编码器观察，缺项保留null。 */
data class CurrentStreamAccepted(val width: Int, val height: Int, val fps: Int, val encoderBitrateBps: ULong)
data class CurrentStreamActual(
    val width: Int?, val height: Int?, val fpsNum: UInt?, val fpsDen: UInt?, val encoderBitrateBps: ULong?,
)
data class CurrentStreamHostObservation(
    val source: String, val processInstance: String, val sessionSerial: ULong,
    val configRevision: ULong, val probeRound: ULong?, val encoder: String, val backend: String,
    val rtspBudgetKbps: UInt, val rtspEncoderBitrateKbps: UInt,
    val accepted: CurrentStreamAccepted, val actual: CurrentStreamActual, val firstIdrPtsUs: Long?,
)
data class CurrentStreamDecoderObservation(
    val source: String, val sinkInstance: ULong, val decoderSerial: ULong,
    val frameIndex: ULong, val ptsUs: Long, val codedWidth: Int, val codedHeight: Int,
    val visibleWidth: Int, val visibleHeight: Int, val implementation: String,
)
data class CurrentStreamPresentedObservation(
    val sinkInstance: ULong, val decoderSerial: ULong, val frameIndex: ULong, val ptsUs: Long, val monotonicUs: ULong,
)

/** 当前revision实际呈现窗口；独立于编码器目标fps，缺少窗口时保持null。 */
data class CurrentStreamMeasured(
    val streamRevision: ULong, val frames: ULong, val windowUs: ULong, val presentedFps: Double,
)
data class CurrentStreamObservation(
    val host: CurrentStreamHostObservation?, val decoder: CurrentStreamDecoderObservation?,
    val firstPresented: CurrentStreamPresentedObservation?, val measured: CurrentStreamMeasured?,
) {
    internal fun requireValid(revision: ULong) {
        host?.let {
            require(it.source in setOf("sunshine_encoder_session", "mediacodec_output_format"))
            require(it.processInstance.isNotBlank() && it.sessionSerial > 0uL && it.configRevision > 0uL)
            require(it.encoder.isNotBlank() && it.backend.isNotBlank())
            require(it.rtspBudgetKbps > 0u && it.rtspEncoderBitrateKbps > 0u)
            require(it.accepted.width in 1..32767 && it.accepted.height in 1..32767)
            require(it.accepted.fps in 1..240 && it.accepted.encoderBitrateBps > 0uL)
            with(it.actual) {
                require(width == null || width in 1..32767)
                require(height == null || height in 1..32767)
                require(fpsNum == null || fpsNum > 0u)
                require(fpsDen == null || fpsDen > 0u)
                require(encoderBitrateBps == null || encoderBitrateBps > 0uL)
            }
        }
        decoder?.let {
            require(it.source in setOf("avcodec_receive_frame", "mediacodec_output_format"))
            require(it.sinkInstance > 0uL && it.decoderSerial > 0uL && it.frameIndex > 0uL)
            require(it.codedWidth in 1..32767 && it.codedHeight in 1..32767)
            require(it.visibleWidth in 1..it.codedWidth && it.visibleHeight in 1..it.codedHeight)
            require(it.implementation.isNotBlank())
        }
        firstPresented?.let { require(it.sinkInstance > 0uL && it.decoderSerial > 0uL && it.frameIndex > 0uL) }
        measured?.let {
            require(it.streamRevision == revision && it.windowUs > 0uL)
            require(it.presentedFps.isFinite() && it.presentedFps >= 0.0)
        }
    }

    /** 同批准的后续流必须有新host session与新sink，不能重新贴上旧回执。 */
    internal fun follows(previous: CurrentStreamObservation?): Boolean {
        if (previous == null) return true
        val h = host ?: return false
        val d = decoder ?: return false
        val oldHost = previous.host ?: return false
        val oldDecoder = previous.decoder ?: return false
        return (h.processInstance != oldHost.processInstance || h.sessionSerial > oldHost.sessionSerial) &&
            d.sinkInstance != oldDecoder.sinkInstance
    }

    /** 只核对回执数据；租约、join和最终ACK由产生applied状态的manager验证。 */
    internal fun confirms(options: CurrentStreamOptions): Boolean {
        val h = host ?: return false
        val d = decoder ?: return false
        val p = firstPresented ?: return false
        val a = h.actual
        val numerator = a.fpsNum ?: return false
        val denominator = a.fpsDen ?: return false
        if (denominator == 0u) return false
        return h.rtspBudgetKbps == options.bitrateKbps &&
            h.accepted.width == options.width && h.accepted.height == options.height && h.accepted.fps == options.fps &&
            a.width == options.width && a.height == options.height &&
            numerator.toULong() == options.fps.toULong() * denominator.toULong() &&
            a.encoderBitrateBps == h.rtspEncoderBitrateKbps.toULong() * 1000uL &&
            h.accepted.encoderBitrateBps == a.encoderBitrateBps &&
            d.visibleWidth == a.width && d.visibleHeight == a.height &&
            d.sinkInstance == p.sinkInstance && d.decoderSerial == p.decoderSerial &&
            d.frameIndex == p.frameIndex && d.ptsUs == p.ptsUs
    }
}
