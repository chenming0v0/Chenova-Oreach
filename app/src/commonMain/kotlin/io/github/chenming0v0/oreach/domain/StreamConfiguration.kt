// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlinx.coroutines.flow.StateFlow

/** 应用内部偏好；不会向冻结的 v1 请求增加字段。码率单位为 kbps。 */
data class StreamPreference(
    val revision: Long = 0, val width: Int = StreamResolution.compatibility.width, val height: Int = StreamResolution.compatibility.height,
    val fps: Int = 30, val bitrateKbps: Int = 8000, val qualityPreset: String? = "高清",
    /** null means automatic; this is a preference, never proof of the active codec. */
    val codec: String? = null,
) {
    val mode get() = StreamMode(width, height, fps)
}

data class StreamMode(val width: Int, val height: Int, val fps: Int)

data class StreamResolution(val width: Int, val height: Int) {
    val valid get() = width in 1..8192 && height in 1..8192

    companion object {
        val compatibility = StreamResolution(1280, 720)
    }
}

fun StreamPreference.atResolution(size: StreamResolution): StreamPreference =
    copy(width = size.width, height = size.height).withFps(fps)

/** 自动档码率随帧率按上游公式重算；固定预设与自定义码率原样保留。 */
fun StreamPreference.withFps(fps: Int): StreamPreference =
    if (qualityPreset == StreamConfigurationPolicy.autoQuality)
        copy(fps = fps, bitrateKbps = StreamConfigurationPolicy.defaultBitrateKbps(StreamMode(width, height, fps)))
    else copy(fps = fps)
enum class StreamModeEvidenceLevel { DeviceDeclared, ConfigureAccepted, LegacyOfferEnvelope }

/** 来源属于本次授权/平台 owner；声明或配置接受都不表示实测吞吐。 */
data class StreamModeEvidence(
    val mode: StreamMode, val codecImplementation: String, val role: MediaRole,
    val level: StreamModeEvidenceLevel, val owner: String, val observedAtMillis: Long,
    val unsupportedReason: String? = null,
    /** Exact advertised wire token; legacy evidence is H.264. */
    val codec: String = "h264",
    /** New codecs require explicit hardware SDR8 evidence; legacy H.264 remains source-compatible. */
    val bitDepth: Int = 8,
    val hdr: Boolean = false,
    val hardware: Boolean = false,
)

data class StreamConfigurationCapability(
    val modes: List<StreamModeEvidence> = emptyList(),
    val minBitrateKbps: Int = StreamConfigurationPolicy.minBitrateKbps,
    val maxBitrateKbps: Int = StreamConfigurationPolicy.maxBitrateKbps,
    val bitrateSource: String = "产品网络预算策略",
    val canConfigureNextStart: Boolean = false, val canChangeCurrent: Boolean = false,
    val reason: String = "当前平台尚未接入流配置",
) {
    fun supports(mode: StreamMode): Boolean = StreamConfigurationPolicy.codecPriority.any { supports(mode, it) }

    fun supports(mode: StreamMode, codec: String): Boolean = codec in StreamConfigurationPolicy.supportedCodecs &&
        listOf(MediaRole.Host, MediaRole.Client).all { role ->
            modes.any {
                it.role == role && it.mode == mode && it.codec == codec && it.unsupportedReason == null &&
                    (it.bitDepth == 8 && !it.hdr && (codec == "h264" || it.hardware))
            }
        }
}

data class StreamAttemptKey(
    val sessionId: String, val authorizationGeneration: ULong,
    val attemptRevision: Long, val target: MediaTarget? = null,
)

enum class StreamConfigurationPhase { Idle, Starting, Submitted, StreamingUnconfirmed, Confirmed, Failed, Closed }

/** 每个实际值自带来源，避免把请求参数冒充远端编码器或解码器回执。 */
data class ObservedStreamValue<T>(val value: T, val source: String, val observedAtMillis: Long)
data class ConfirmedStream(
    val attempt: StreamAttemptKey,
    val encodedWidth: ObservedStreamValue<Int>? = null,
    val encodedHeight: ObservedStreamValue<Int>? = null,
    val encoderTargetFps: ObservedStreamValue<Int>? = null,
    val encoderTargetBitrateKbps: ObservedStreamValue<Int>? = null,
    val decodedWidth: ObservedStreamValue<Int>? = null,
    val decodedHeight: ObservedStreamValue<Int>? = null,
    val encoderName: ObservedStreamValue<String>? = null,
    val decoderName: ObservedStreamValue<String>? = null,
)

data class StreamConfigurationState(
    val nextPreference: StreamPreference = StreamPreference(),
    val submittedPreference: StreamPreference? = null,
    val attempt: StreamAttemptKey? = null,
    val phase: StreamConfigurationPhase = StreamConfigurationPhase.Idle,
    val capability: StreamConfigurationCapability = StreamConfigurationCapability(),
    val confirmed: ConfirmedStream? = null, val error: String? = null,
    val startOptions: CurrentStreamOptions? = null,
    val waitingBitrate: StreamPreference? = null,
    val currentStream: CurrentStreamAttachment? = null,
    val currentChange: CurrentStreamChange? = null,
    val currentStreamRetired: Boolean = false,
    val devicePreferences: Map<String, StreamPreference> = emptyMap(),
    val activeDeviceKey: String? = null,
    val defaultPreference: StreamPreference = nextPreference,
) {
    fun preferenceFor(key: String?): StreamPreference = when (key) {
        null, activeDeviceKey -> nextPreference
        else -> devicePreferences[key] ?: defaultPreference
    }
}

sealed interface StreamChangeResult {
    data object AppliedInPlace : StreamChangeResult
    data class SavedForNextStart(val revision: Long) : StreamChangeResult
    data class Unsupported(val reason: String) : StreamChangeResult
    data class Failed(val reason: String) : StreamChangeResult
    data class Current(val result: CurrentStreamChangeResult) : StreamChangeResult
}

interface StreamConfigurationPort {
    val streamConfiguration: StateFlow<StreamConfigurationState>
    val inputBarrier: MediaInputBarrier? get() = null
    suspend fun saveNextStart(value: StreamPreference): StreamChangeResult
    suspend fun saveDevicePreference(key: String, value: StreamPreference): StreamChangeResult =
        StreamChangeResult.Unsupported("当前平台不支持按设备保存画质")
    suspend fun changeCurrent(target: MediaTarget, value: StreamPreference): StreamChangeResult
    suspend fun applyPreference(target: MediaTarget, value: StreamPreference): StreamChangeResult = changeCurrent(target, value)
    suspend fun changeWaitingBitrate(target: MediaTarget, value: StreamPreference): StreamChangeResult =
        StreamChangeResult.Unsupported("已保存，等待画面就绪")
    suspend fun changeDisplay(target: MediaTarget, id: String): StreamChangeResult = StreamChangeResult.Unsupported("本次连接不支持切屏")
}

data class StreamStartAttempt(val key: StreamAttemptKey, val preference: StreamPreference)
