// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.media.client.NativeBridge
import org.json.JSONArray
import org.json.JSONObject

/** 平台只提供本次能力证据，偏好与启动状态由公共 owner 管理。 */
internal class AndroidStreamConfiguration(
    private val decoderEvidence: (String, Int, Int, Int) -> String = NativeBridge::modeEvidence,
    private val now: () -> Long = System::currentTimeMillis,
    val owner: StreamConfigurationOwner = StreamConfigurationOwner(),
) {

    suspend fun validate(attempt: StreamStartAttempt, offer: JSONObject, nativeClient: JSONObject? = null): StreamPreference {
        check(offer.getString("session_id") == attempt.key.sessionId &&
            offer.getString("generation").toULong() == attempt.key.authorizationGeneration) { "可信画面offer上下文不匹配" }
        val display = displaySize(offer)
        val sizes = candidateSizes(offer)
        val local = JSONArray()
        val remoteCodecs = offer.getJSONArray("codecs")
        val nativeCodecs = nativeClient?.optJSONArray("codecs")
        val offeredTokens = (0 until remoteCodecs.length()).map { remoteCodecs.getJSONObject(it).getString("codec") }.distinct()
        for (codec in offeredTokens) for (size in sizes) for (fps in StreamConfigurationPolicy.framesPerSecond) {
            // JNI 按最终 MIME 与精确尺寸/fps 查询，不能把其他 codec 或帧率结论借过来。
            val rows = JSONArray(decoderEvidence(codec, size.width, size.height, fps))
            for (index in 0 until rows.length()) {
                val row = rows.getJSONObject(index)
                if (!row.has("codec")) row.put("codec", codec)
                val implementation = row.optString("implementation")
                val native = nativeCodecs?.let { candidates -> (0 until candidates.length()).map { candidates.getJSONObject(it) }
                    .firstOrNull { it.optString("codec") == codec && supportsDecoderEvidence(it, codec, implementation) } }
                if (nativeCodecs != null && native == null) {
                    row.put("supported", false).put("reason", "随包解码器未公布该 $codec SDR8 implementation")
                } else if (native != null) {
                    // 精确模式来自 codec-specific JNI 查询；能力 payload 证明实现硬件/SDR 属性。
                    row.put("hardware", native.optBoolean("hardware", false)).put("bit_depth", 8).put("hdr", false)
                }
                local.put(row)
            }
        }
        val capability = capability(attempt, offer, local, now())
        val resolved = checkNotNull(owner.selectForStart(attempt.key, capability, display)) { "cancelled: 启动配置已失效" }
        StreamConfigurationPolicy.validateForStart(resolved, capability)?.let { error(it) }
        return resolved
    }

    private fun displaySize(offer: JSONObject) = offer.optJSONObject("display")?.let {
        StreamResolution(it.optInt("width"), it.optInt("height"))
    }

    private fun candidateSizes(offer: JSONObject): List<StreamResolution> {
        val codecs = offer.getJSONArray("codecs")
        return (listOfNotNull(displaySize(offer), StreamResolution.compatibility) + (0 until codecs.length()).map {
            val codec = codecs.getJSONObject(it)
            StreamResolution(codec.getInt("max_width"), codec.getInt("max_height"))
        }).filter { it.valid }.distinct()
    }

    private fun supportsAdvertisedMode(codec: JSONObject, token: String, width: Int, height: Int, fps: Int): Boolean {
        val depth = codec.optJSONArray("bit_depths") ?: return false
        val eightBit = (0 until depth.length()).any { depth.optInt(it) == 8 }
        val dimensions = if (token == "h264")
            width <= codec.optInt("max_width") && height <= codec.optInt("max_height") && fps <= codec.optInt("max_fps")
        else width == codec.optInt("max_width") && height == codec.optInt("max_height") && fps == codec.optInt("max_fps")
        return eightBit && !codec.optBoolean("hdr", true) && codec.optString("implementation").isNotBlank() && dimensions &&
            (token == "h264" || codec.optBoolean("hardware", false))
    }

    private fun supportsDecoderEvidence(codec: JSONObject, token: String, implementation: String): Boolean {
        val depth = codec.optJSONArray("bit_depths") ?: return false
        val eightBit = (0 until depth.length()).any { depth.optInt(it) == 8 }
        return eightBit && !codec.optBoolean("hdr", true) && codec.optString("codec") == token &&
            (implementation.isEmpty() || codec.optString("implementation") == implementation) &&
            (token == "h264" || codec.optBoolean("hardware", false))
    }

    internal fun capability(attempt: StreamStartAttempt, offer: JSONObject, local: JSONArray, at: Long): StreamConfigurationCapability {
        val codecs = offer.getJSONArray("codecs")
        val source = "${attempt.key.sessionId}/${attempt.key.authorizationGeneration}/${attempt.key.attemptRevision}"
        val sizes = candidateSizes(offer)
        val evidence = sizes.flatMap(StreamConfigurationPolicy::modesFor).flatMap { mode ->
            // 同一条能力同时满足全部字段，禁止组合不同 codec 的独立最大值。
            StreamConfigurationPolicy.codecPriority.flatMap { token ->
                val remote = (0 until codecs.length()).map { codecs.getJSONObject(it) }.firstOrNull {
                    it.optString("codec") == token && supportsAdvertisedMode(it, token, mode.width, mode.height, mode.fps)
                }
                val decoder = (0 until local.length()).map { local.getJSONObject(it) }.firstOrNull {
                    it.optString("codec") == token && it.optInt("width") == mode.width &&
                        it.optInt("height") == mode.height && it.optInt("fps") == mode.fps &&
                        (token == "h264" || it.optBoolean("hardware", false))
                }
                listOf(
                    StreamModeEvidence(mode, remote?.optString("implementation").orEmpty(), MediaRole.Host,
                        if (token == "h264") StreamModeEvidenceLevel.LegacyOfferEnvelope else StreamModeEvidenceLevel.DeviceDeclared,
                        "trusted-offer/$source", at,
                        if (remote == null) "可信对端能力未包含该 $token SDR8 模式" else null,
                        codec = token, bitDepth = 8, hdr = false, hardware = remote?.optBoolean("hardware", false) == true),
                    StreamModeEvidence(mode, decoder?.optString("implementation").orEmpty(), MediaRole.Client,
                        StreamModeEvidenceLevel.DeviceDeclared, "moonlight-selected/$source", at,
                        if (decoder?.optBoolean("supported") == true) null else decoder?.optString("reason") ?: "本机 $token decoder 缺少精确模式证据",
                        codec = token, bitDepth = decoder?.optInt("bit_depth", 8) ?: 8,
                        hdr = decoder?.optBoolean("hdr", false) ?: false,
                        hardware = decoder?.optBoolean("hardware", false) == true),
                )
            }
        }
        return StreamConfigurationCapability(modes = evidence, canConfigureNextStart = true,
            reason = "新连接按双方模式能力验证；当前会话修改需要后续控制协议")
    }
}
