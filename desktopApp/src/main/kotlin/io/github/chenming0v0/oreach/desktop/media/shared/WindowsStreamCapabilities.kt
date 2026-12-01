// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import io.github.chenming0v0.oreach.desktop.media.app.text
import io.github.chenming0v0.oreach.domain.*
import kotlinx.serialization.json.*

/** 仅消费本进程 native 来源；固定样本探测仍不提供 FPS 配置接受证据。 */
internal object WindowsStreamCapabilities {
    private const val sampleProbeImplementation = "moonlight-ffmpeg-h264-auto-sample-v1"
    private val defaultMode = StreamMode(1280, 720, 30)

    fun read(
        offer: String, authorization: MediaAuthorization, local: JsonObject,
        key: StreamAttemptKey, observedAtMillis: Long = System.currentTimeMillis(),
    ): StreamConfigurationCapability {
        check(key.sessionId == authorization.sessionId && key.authorizationGeneration == authorization.generation)
        val host = checkedHostOffer(offer, authorization)
        check(local["schema_version"] == JsonPrimitive(1)) { "本机媒体能力版本无效。" }
        val client = local.getValue("client").jsonObject
        val hostCodecs = host.getValue("codecs").jsonArray.map { it.jsonObject }
        val clientCodecs = client.getValue("codecs").jsonArray.map { it.jsonObject }
        val owner = "${key.sessionId}/${key.authorizationGeneration}/${key.attemptRevision}"
        val evidence = StreamConfigurationPolicy.modes.flatMap { mode ->
            val hostCodec = matchingCodec(hostCodecs, mode)
            val clientCodec = clientCodecs.firstOrNull { clientModeReason(it, mode) == null }
                ?: clientCodecs.firstOrNull { it.text("implementation") == sampleProbeImplementation }
                ?: matchingCodec(clientCodecs, mode)
            val clientReason = when {
                client["compiled"] != JsonPrimitive(true) || client["available"] != JsonPrimitive(true) -> unavailableReason(client)
                else -> clientModeReason(clientCodec, mode)
            }
            listOf(
                StreamModeEvidence(mode, hostCodec?.text("implementation").orEmpty(), MediaRole.Host,
                    StreamModeEvidenceLevel.LegacyOfferEnvelope, "trusted-offer:$owner", observedAtMillis,
                    if (hostCodec == null) "可信 host offer 没有同一条 H.264/8-bit 能力覆盖该模式" else null),
                // AUTO 逐候选初始化只验证固定720p60样本；默认30仍使用既有合同级别。
                StreamModeEvidence(mode, clientCodec?.text("implementation").orEmpty(), MediaRole.Client,
                    StreamModeEvidenceLevel.LegacyOfferEnvelope, "windows-client:$owner", observedAtMillis, clientReason),
            )
        }
        return StreamConfigurationCapability(
            modes = evidence, minBitrateKbps = StreamConfigurationPolicy.minBitrateKbps,
            maxBitrateKbps = StreamConfigurationPolicy.maxBitrateKbps,
            bitrateSource = "产品网络预算策略；Sunshine 编码目标另按 FEC、音频及开销计算",
            canConfigureNextStart = true, canChangeCurrent = false,
            reason = "按本次可信 offer 与本机能力核验；当前会话修改需要重新连接和新批准",
        )
    }

    private fun unavailableReason(client: JsonObject): String {
        val detail = (client["reason"] as? JsonObject)?.text("detail")
        val reason = when (detail) {
            "desktop_output_unavailable" -> "当前没有可探测的桌面输出"
            "desktop_output_changed_during_probe" -> "探测期间显示设备发生变化，请重试"
            "sdl_resources_in_use" -> "原生图像或音频资源忙，请在停止后重试"
            "sdl_video_initialization_failed", "probe_window_creation_failed" -> "无法创建图像输出资源"
            "decoder_or_renderer_initialization_failed" -> "Moonlight 解码器或渲染器初始化失败"
            "decoder_probe_exception", "capability_probe_exception" -> "原生候选能力探测失败"
            "not_probed" -> "尚无空闲状态下的能力探测结果"
            else -> null
        }
        return "本机解码器当前不可用" + if (reason == null) "" else "：$reason"
    }

    private fun clientModeReason(codec: JsonObject?, mode: StreamMode): String? {
        if (codec == null) return "本机没有同一条 H.264/8-bit 能力覆盖该模式"
        if (codec.text("implementation") == sampleProbeImplementation) {
            // 来源版本与完整包络共同构成固定合同；未知字段版本或被抬高的上限不得借此放行。
            val validEnvelope = codec["codec"] == JsonPrimitive("h264") &&
                codec["max_width"] == JsonPrimitive(1280) && codec["max_height"] == JsonPrimitive(720) &&
                codec["max_fps"] == JsonPrimitive(30) && codec["bit_depths"] == JsonArray(listOf(JsonPrimitive(8))) &&
                codec["hdr"] == JsonPrimitive(false)
            if (!validEnvelope) return "本机 AUTO 样本探测来源的默认包络无效，需重新读取受控 native 能力"
            if (mode != defaultMode) return "Moonlight testOnly 未验证目标 FPS，尚无该模式的精确配置证据"
            return null
        }
        if (matchingCodec(listOf(codec), mode) == null) return "本机没有同一条 H.264/8-bit 能力覆盖该模式"
        if (mode != defaultMode || codec.text("implementation") != "moonlight-ffmpeg-h264") {
            return "Windows 解码器尚无该模式的精确配置证据；未知来源或整数上限不能证明高帧率可用"
        }
        return null
    }

    internal fun matchingCodec(codecs: List<JsonObject>, mode: StreamMode): JsonObject? = codecs.firstOrNull { codec ->
        codec["codec"] == JsonPrimitive("h264") &&
            codec.getValue("bit_depths").jsonArray.contains(JsonPrimitive(8)) &&
            mode.width <= codec.getValue("max_width").jsonPrimitive.int &&
            mode.height <= codec.getValue("max_height").jsonPrimitive.int &&
            mode.fps <= codec.getValue("max_fps").jsonPrimitive.int
    }
}
