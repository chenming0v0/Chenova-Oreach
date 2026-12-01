// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import io.github.chenming0v0.oreach.desktop.media.app.text
import io.github.chenming0v0.oreach.domain.*
import kotlinx.serialization.json.*

/** v1 包络只逐条匹配；Windows 的整数上限不提供精确高帧率配置证据。 */
internal object WindowsStreamCapabilities {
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
            val clientCodec = matchingCodec(clientCodecs, mode)
            val clientReason = when {
                client["compiled"] != JsonPrimitive(true) || client["available"] != JsonPrimitive(true) -> "本机解码器当前不可用"
                clientCodec == null -> "本机没有同一条 H.264/8-bit 能力覆盖该模式"
                mode != StreamMode(1280, 720, 30) || clientCodec.text("implementation") != "moonlight-ffmpeg-h264" ->
                    "Windows 解码器尚无该模式的精确配置证据；整数上限不能证明高帧率可用"
                else -> null
            }
            listOf(
                StreamModeEvidence(mode, hostCodec?.text("implementation").orEmpty(), MediaRole.Host,
                    StreamModeEvidenceLevel.LegacyOfferEnvelope, "trusted-offer:$owner", observedAtMillis,
                    if (hostCodec == null) "可信 host offer 没有同一条 H.264/8-bit 能力覆盖该模式" else null),
                // 已有默认合同允许 720p30；软件 720p60 自检不等于 AUTO 的逐模式探测。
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

    internal fun matchingCodec(codecs: List<JsonObject>, mode: StreamMode): JsonObject? = codecs.firstOrNull { codec ->
        codec["codec"] == JsonPrimitive("h264") &&
            codec.getValue("bit_depths").jsonArray.contains(JsonPrimitive(8)) &&
            mode.width <= codec.getValue("max_width").jsonPrimitive.int &&
            mode.height <= codec.getValue("max_height").jsonPrimitive.int &&
            mode.fps <= codec.getValue("max_fps").jsonPrimitive.int
    }
}
