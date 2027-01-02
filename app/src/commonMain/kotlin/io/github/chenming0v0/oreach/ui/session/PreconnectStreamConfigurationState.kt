// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*

internal data class PreconnectStreamChoice<T>(val value: T, val reason: String?) {
    val enabled get() = reason == null
}

/** 连接确认没有本次 offer；失败页也只接受仍属于本次目标和授权的证据。 */
internal fun preconnectCapability(
    snapshot: UiSnapshot, target: SavedDevice?, inspectCurrentAttempt: Boolean,
): StreamConfigurationCapability? {
    if (!inspectCurrentAttempt || target == null) return null
    val auth = snapshot.media.authorization ?: return null
    val config = snapshot.media.streamConfiguration
    val attempt = config.attempt ?: return null
    val profile = if (auth.source == MediaAuthorizationSource.Tailscale) TAILSCALE_IDENTITY else auth.profileId
    if (auth.role != MediaRole.Client || auth.peerDeviceId != target.id || profile != target.profileId ||
        auth.sessionId != attempt.sessionId || auth.generation != attempt.authorizationGeneration ||
        (attempt.target != null && attempt.target != snapshot.media.target) ||
        config.phase in listOf(StreamConfigurationPhase.Idle, StreamConfigurationPhase.Closed) ||
        config.capability.modes.isEmpty()) return null
    return config.capability
}

/** 选中值始终读取真实快照，保存完成前不提前打勾，也不触发连接或重试。 */
internal class PreconnectStreamConfigurationState(
    private val snapshot: () -> UiSnapshot,
    private val target: SavedDevice?,
    private val inspectCurrentAttempt: Boolean = false,
    private val available: () -> Boolean,
    private val refresh: () -> Unit,
    private val dispatch: (UiAction, (UiResult) -> Unit) -> Unit,
) {
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    val preference get() = snapshot().media.streamConfiguration.preferenceFor(target?.trustKey)
    val capability get() = preconnectCapability(snapshot(), target, inspectCurrentAttempt)
    val canEdit get() = available() && !busy

    fun reason(value: StreamPreference): String? = when {
        !available() -> "当前页面未连接运行时"
        else -> capability?.let { StreamConfigurationPolicy.validateForStart(value, it) }
            ?: StreamConfigurationPolicy.validate(value)
    }

    fun codecChoices() = listOf(null, "av1", "hevc", "h264").map { codec ->
        PreconnectStreamChoice(codec, reason(preference.copy(codec = codec)))
    }
    fun saveCodec(codec: String?) = save(preference.copy(codec = codec))

    fun fpsChoices() = StreamConfigurationPolicy.framesPerSecond.map { fps ->
        PreconnectStreamChoice(fps, reason(preference.withFps(fps)))
    }
    fun qualityChoices() = StreamConfigurationPolicy.qualityNames.mapNotNull { name ->
        val bitrate = StreamConfigurationPolicy.bitrateKbps(name, preference.mode) ?: return@mapNotNull null
        PreconnectStreamChoice(name, reason(preference.copy(bitrateKbps = bitrate, qualityPreset = name)))
    }
    fun saveFps(fps: Int) = save(preference.withFps(fps))
    fun saveQuality(name: String) {
        val bitrate = StreamConfigurationPolicy.bitrateKbps(name, preference.mode) ?: return
        save(preference.copy(bitrateKbps = bitrate, qualityPreset = name))
    }
    fun saveBitrate(mbps: Int) {
        if (mbps !in StreamConfigurationPolicy.bitrateRangeMbps) { error = StreamConfigurationPolicy.bitrateRangeMessage; return }
        save(preference.copy(bitrateKbps = mbps * 1000, qualityPreset = null))
    }
    fun restoreDefaults() = save(StreamPreference(revision = preference.revision), defaults = true)

    fun reload() {
        if (busy) return
        refresh()
        error = null
        message = "已重读当前偏好，请重新选择。"
    }

    private fun save(value: StreamPreference, defaults: Boolean = false) {
        if (busy) return
        // 恢复默认只保存产品默认偏好，能力检查仍由下一次真实启动完成。
        val problem = if (defaults && available()) StreamConfigurationPolicy.validate(value) else reason(value)
        if (problem != null) { error = problem; message = null; return }
        busy = true
        error = null
        message = null
        dispatch(UiAction.SaveNextStreamConfiguration(value, target?.trustKey)) { result ->
            busy = false
            when (result) {
                is UiResult.Completed -> message = result.message
                is UiResult.Unavailable -> error = result.reason
                is UiResult.Accepted -> message = "保存请求已提交，请重读当前设置确认结果。"
            }
        }
    }
}
