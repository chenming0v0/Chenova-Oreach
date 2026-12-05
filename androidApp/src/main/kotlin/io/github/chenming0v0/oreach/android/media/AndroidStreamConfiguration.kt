// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.media.client.MoonlightCapabilities
import org.json.JSONArray
import org.json.JSONObject

/** 平台只提供本次能力证据，偏好与启动状态由公共 owner 管理。 */
internal class AndroidStreamConfiguration(
    private val decoderEvidence: (Int, Int) -> String = MoonlightCapabilities::modeEvidence,
    private val now: () -> Long = System::currentTimeMillis,
    val owner: StreamConfigurationOwner = StreamConfigurationOwner(),
) {

    fun validate(attempt: StreamStartAttempt, offer: JSONObject, nativeClient: JSONObject? = null): StreamPreference {
        check(offer.getString("session_id") == attempt.key.sessionId &&
            offer.getString("generation").toULong() == attempt.key.authorizationGeneration) { "可信画面offer上下文不匹配" }
        val display = displaySize(offer)
        val sizes = candidateSizes(offer)
        val local = JSONArray()
        val nativeCodecs = nativeClient?.getJSONArray("codecs")
        for (size in sizes) {
            // 使用随包媒体库实际能提交的尺寸，兼容只公布 720p 的旧版 JNI。
            if (nativeCodecs != null && (0 until nativeCodecs.length()).none { index ->
                    val c = nativeCodecs.getJSONObject(index)
                    c.getString("codec") == "h264" && c.getInt("max_width") == size.width && c.getInt("max_height") == size.height
                }) continue
            val rows = JSONArray(decoderEvidence(size.width, size.height))
            for (index in 0 until rows.length()) local.put(rows.getJSONObject(index))
        }
        val capability = capability(attempt, offer, local, now())
        val resolved = StreamConfigurationPolicy.resolve(attempt.preference, display, capability)
        check(owner.capabilities(attempt.key, capability, display)) { "cancelled: 启动配置已失效" }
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

    internal fun capability(attempt: StreamStartAttempt, offer: JSONObject, local: JSONArray, at: Long): StreamConfigurationCapability {
        val codecs = offer.getJSONArray("codecs")
        val source = "${attempt.key.sessionId}/${attempt.key.authorizationGeneration}/${attempt.key.attemptRevision}"
        val display = displaySize(offer)
        val sizes = candidateSizes(offer)
        val evidence = sizes.flatMap(StreamConfigurationPolicy::modesFor).flatMap { mode ->
            // 同一条能力同时满足全部字段，禁止组合不同 codec 的独立最大值。
            val remote = (0 until codecs.length()).map { codecs.getJSONObject(it) }.firstOrNull { codec ->
                val depths = codec.getJSONArray("bit_depths")
                codec.getString("codec") == "h264" &&
                    (0 until depths.length()).any { depths.getInt(it) == 8 } &&
                    mode.width <= codec.getInt("max_width") && mode.height <= codec.getInt("max_height") && mode.fps <= codec.getInt("max_fps") &&
                    (display == null || (codec.getInt("max_width") == mode.width && codec.getInt("max_height") == mode.height))
            }
            val decoder = (0 until local.length()).map { local.getJSONObject(it) }.firstOrNull {
                it.getInt("width") == mode.width && it.getInt("height") == mode.height && it.getInt("fps") == mode.fps
            }
            listOf(
                StreamModeEvidence(mode, remote?.getString("implementation").orEmpty(), MediaRole.Host,
                    StreamModeEvidenceLevel.LegacyOfferEnvelope, "trusted-offer/$source", at,
                    if (remote == null) "可信对端能力未包含该 H264 模式" else null),
                StreamModeEvidence(mode, decoder?.optString("implementation").orEmpty(), MediaRole.Client,
                    StreamModeEvidenceLevel.DeviceDeclared, "moonlight-selected/$source", at,
                    if (decoder?.optBoolean("supported") == true) null else decoder?.optString("reason") ?: "本机 decoder 缺少精确模式证据"),
            )
        }
        return StreamConfigurationCapability(modes = evidence, canConfigureNextStart = true,
            reason = "新连接按双方模式能力验证；当前会话修改需要后续控制协议")
    }
}
