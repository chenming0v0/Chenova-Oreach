// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import io.github.chenming0v0.oreach.desktop.media.app.text
import io.github.chenming0v0.oreach.domain.*
import kotlinx.serialization.json.*

/** 消费本进程 native 的版本化配置证据；配置接受与真实流吞吐分开。 */
internal object WindowsStreamCapabilities {
    private const val sampleProbeImplementation = "moonlight-ffmpeg-h264-auto-sample-v1"
    private const val configProbeImplementation = "moonlight-ffmpeg-h264-auto-config-v2"
    private const val displayProbeImplementation = "moonlight-ffmpeg-h264-display-config-v1"
    private const val exactHardwareProbeImplementation = "moonlight-ffmpeg-hardware-exact-config-v1"
    private val configuredFrameRates = setOf(30, 60, 90, 120, 144)
    private val defaultMode = StreamMode(1280, 720, 30)
    private val codecs = listOf("av1", "hevc", "h264")

    fun read(
        offer: String, authorization: MediaAuthorization, local: JsonObject,
        key: StreamAttemptKey, observedAtMillis: Long = System.currentTimeMillis(),
    ): StreamConfigurationCapability {
        check(key.sessionId == authorization.sessionId && key.authorizationGeneration == authorization.generation)
        return fromOffer(checkedHostOffer(offer, authorization), local,
            "${key.sessionId}/${key.authorizationGeneration}/${key.attemptRevision}", observedAtMillis)
    }

    fun fromOffer(host: JsonObject, local: JsonObject, owner: String, observedAtMillis: Long): StreamConfigurationCapability {
        check(local["schema_version"] == JsonPrimitive(1)) { "本机媒体能力版本无效。" }
        val client = local.getValue("client").jsonObject
        val hostCodecs = host.getValue("codecs").jsonArray.map { it.jsonObject }
        val clientCodecs = client.getValue("codecs").jsonArray.map { it.jsonObject }
        val legacyCodecs = clientCodecs.filter { it.text("codec") == "h264" && it.text("implementation") != displayProbeImplementation }
        val ambiguousConfig = legacyCodecs.any { it.text("implementation") == configProbeImplementation } &&
            legacyCodecs.count { it.text("implementation") == configProbeImplementation } != 1
        val display = host["display"] as? JsonObject
        val size = display?.let { StreamResolution(it.getValue("width").jsonPrimitive.int, it.getValue("height").jsonPrimitive.int) }
        val sizes = (listOfNotNull(size?.takeIf { it.valid }, StreamResolution.compatibility) +
            hostCodecs.mapNotNull(::resolutionOf) + clientCodecs.mapNotNull(::resolutionOf)).distinct()
        val advertisedCodecs = codecs.filter { codec -> (hostCodecs + clientCodecs).any { it.text("codec") == codec } }
        val evidence = sizes.flatMap(StreamConfigurationPolicy::modesFor).flatMap { mode ->
            advertisedCodecs.flatMap { codec ->
                val hostCodec = (if (size == null) null else matchingCodec(hostCodecs.filter {
                    it.getValue("max_width").jsonPrimitive.int == mode.width && it.getValue("max_height").jsonPrimitive.int == mode.height
                }, mode, codec, requireDecoderProbe = false)) ?: matchingCodec(hostCodecs, mode, codec, requireDecoderProbe = false)
                val clientCodec = clientCodecs.firstOrNull { it.text("codec") == codec && clientModeReason(it, mode, codec) == null }
                    ?: clientCodecs.firstOrNull { it.text("codec") == codec && matchingCodec(listOf(it), mode, codec, requireDecoderProbe = true) != null }
                val clientReason = when {
                    client["compiled"] != JsonPrimitive(true) || client["available"] != JsonPrimitive(true) -> unavailableReason(client)
                    ambiguousConfig && codec == "h264" -> "本机配置探测包络无效，需重新读取单条连续候选能力"
                    else -> clientModeReason(clientCodec, mode, codec)
                }
                listOf(
                    StreamModeEvidence(mode, hostCodec?.text("implementation").orEmpty(), MediaRole.Host,
                        StreamModeEvidenceLevel.LegacyOfferEnvelope, "trusted-offer:$owner", observedAtMillis,
                        if (hostCodec == null) "可信 host offer 没有同一条 ${codecLabel(codec)}/8-bit SDR 能力覆盖该模式" else null,
                        codec = codec, bitDepth = hostCodec?.let(::sdrBitDepth) ?: 8,
                        hdr = hostCodec?.get("hdr") == JsonPrimitive(true),
                        hardware = hostCodec?.get("hardware") == JsonPrimitive(true)),
                    StreamModeEvidence(mode, clientCodec?.text("implementation").orEmpty(), MediaRole.Client,
                        if (clientReason == null && clientCodec?.text("implementation") in setOf(configProbeImplementation, displayProbeImplementation) ||
                            clientReason == null && codec != "h264") StreamModeEvidenceLevel.ConfigureAccepted
                        else StreamModeEvidenceLevel.LegacyOfferEnvelope,
                        "windows-client:$owner", observedAtMillis, clientReason, codec = codec,
                        bitDepth = clientCodec?.let(::sdrBitDepth) ?: 8,
                        hdr = clientCodec?.get("hdr") == JsonPrimitive(true),
                        hardware = clientCodec?.get("hardware") == JsonPrimitive(true)),
                )
            }
        }
        return StreamConfigurationCapability(
            modes = evidence, minBitrateKbps = StreamConfigurationPolicy.minBitrateKbps,
            maxBitrateKbps = StreamConfigurationPolicy.maxBitrateKbps,
            bitrateSource = "产品网络预算策略；Sunshine 编码目标另按 FEC、音频及开销计算",
            canConfigureNextStart = true, canChangeCurrent = false,
            reason = "按当前连接与本机能力核验，重新连接后可应用新配置",
        )
    }

    private fun resolutionOf(codec: JsonObject): StreamResolution? = try {
        StreamResolution(codec.getValue("max_width").jsonPrimitive.int, codec.getValue("max_height").jsonPrimitive.int).takeIf { it.valid }
    } catch (_: Exception) { null }

    private fun codecLabel(codec: String) = when (codec) { "av1" -> "AV1"; "hevc" -> "HEVC"; else -> "H.264" }

    private fun unavailableReason(client: JsonObject): String {
        val detail = (client["reason"] as? JsonObject)?.text("detail")
        val reason = when (detail) {
            "desktop_output_unavailable" -> "当前没有可探测的桌面输出"
            "desktop_output_changed_during_probe" -> "探测期间显示设备发生变化，请重试"
            "sdl_resources_in_use", "moonlight_bridge_in_use" -> "原生图像或音频资源忙，请在停止后重试"
            "sdl_video_initialization_failed", "probe_window_creation_failed" -> "无法创建图像输出资源"
            "decoder_or_renderer_initialization_failed" -> "Moonlight 解码器或渲染器初始化失败"
            "decoder_pull_not_ready" -> "Moonlight 解码线程未进入受控等待，请重试"
            "probe_renderer_error" -> "Moonlight 渲染器配置失败"
            "decoder_probe_exception", "capability_probe_exception" -> "原生候选能力探测失败"
            "not_probed" -> "尚无空闲状态下的能力探测结果"
            else -> null
        }
        return "本机解码器当前不可用" + if (reason == null) "" else "：$reason"
    }

    private fun clientModeReason(codecRecord: JsonObject?, mode: StreamMode, codec: String): String? {
        if (codecRecord == null) return "本机没有同一条 ${codecLabel(codec)}/8-bit SDR 能力覆盖该模式"
        if (!validSdr8(codecRecord)) return "本机解码器未确认 SDR 8-bit 能力"
        if (codec != "h264") {
            if (codecRecord.text("implementation") != exactHardwareProbeImplementation) return "本机没有该编码格式的逐模式硬解探测证据"
            if (codecRecord["hardware"] != JsonPrimitive(true)) return "${codecLabel(codec)} 仅允许已确认的硬件解码能力"
            return if (exactTuple(codecRecord, mode)) null else "本机解码器未逐模式确认该尺寸和帧率"
        }
        if (codecRecord.text("implementation") == displayProbeImplementation) {
            val maximum = (codecRecord["max_fps"] as? JsonPrimitive)?.intOrNull
            val exact = codecRecord["max_width"] == JsonPrimitive(mode.width) && codecRecord["max_height"] == JsonPrimitive(mode.height) &&
                maximum in configuredFrameRates
            return if (exact && mode.fps <= requireNotNull(maximum)) null else "本机解码器未接受该尺寸和帧率"
        }
        if (codecRecord.text("implementation") == configProbeImplementation) {
            val maximum = (codecRecord["max_fps"] as? JsonPrimitive)?.intOrNull
            val validEnvelope = codecRecord["max_width"] == JsonPrimitive(1280) && codecRecord["max_height"] == JsonPrimitive(720) &&
                maximum in configuredFrameRates && codecRecord["max_fps"] == JsonPrimitive(maximum)
            if (!validEnvelope) return "本机配置探测包络无效，需重新读取受控 native 能力"
            if (mode.width != 1280 || mode.height != 720 || mode.fps !in configuredFrameRates || mode.fps > requireNotNull(maximum)) {
                return "本机尚未验证该模式，请重新探测或选择已验证的档位"
            }
            return null
        }
        if (codecRecord.text("implementation") == sampleProbeImplementation) {
            val validEnvelope = codecRecord["max_width"] == JsonPrimitive(1280) && codecRecord["max_height"] == JsonPrimitive(720) &&
                codecRecord["max_fps"] == JsonPrimitive(30)
            if (!validEnvelope) return "本机 AUTO 样本探测来源的默认包络无效，需重新读取受控 native 能力"
            if (mode != defaultMode) return "Moonlight testOnly 未验证目标 FPS，尚无该模式的精确配置证据"
            return null
        }
        if (matchingCodec(listOf(codecRecord), mode, codec, requireDecoderProbe = true) == null) return "本机没有同一条 H.264/8-bit 能力覆盖该模式"
        return if (mode == defaultMode && codecRecord.text("implementation") == "moonlight-ffmpeg-h264") null
            else "Windows 解码器尚无该模式的精确配置证据；未知来源或整数上限不能证明高帧率可用"
    }

    private fun sdrBitDepth(codec: JsonObject): Int =
        (codec["bit_depths"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }?.firstOrNull { it == 8 }
            ?: (codec["bit_depths"] as? JsonArray)?.firstNotNullOfOrNull { (it as? JsonPrimitive)?.intOrNull } ?: 0

    private fun validSdr8(codec: JsonObject): Boolean = codec["hdr"] == JsonPrimitive(false) &&
        (codec["bit_depths"] as? JsonArray)?.contains(JsonPrimitive(8)) == true

    private fun exactTuple(codec: JsonObject, mode: StreamMode): Boolean =
        codec["max_width"] == JsonPrimitive(mode.width) && codec["max_height"] == JsonPrimitive(mode.height) &&
            codec["max_fps"] == JsonPrimitive(mode.fps)

    internal fun matchingCodec(codecs: List<JsonObject>, mode: StreamMode, codec: String = "h264", requireDecoderProbe: Boolean = false): JsonObject? = codecs.firstOrNull { record ->
        record.text("codec") == codec && validSdr8(record) && when (codec) {
            "h264" -> mode.width <= record.getValue("max_width").jsonPrimitive.int &&
                mode.height <= record.getValue("max_height").jsonPrimitive.int && mode.fps <= record.getValue("max_fps").jsonPrimitive.int
            "hevc", "av1" -> (!requireDecoderProbe || record.text("implementation") == exactHardwareProbeImplementation) &&
                record["hardware"] == JsonPrimitive(true) && exactTuple(record, mode)
            else -> false
        }
    }
}
