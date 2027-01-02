// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.SecretStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 平台在第一次挂起前 begin；回调携带原 attempt，停止后不能重新写活。 */
class StreamConfigurationOwner(secrets: SecretStore? = null) : StreamConfigurationPort {
    private val preferences = secrets?.let(::StreamPreferenceStorage)
    private val preferenceGate = Mutex()
    private var preferencesLoaded = false
    private val mutable = MutableStateFlow(StreamConfigurationState(capability = waitingCapability()))
    override val streamConfiguration = mutable.asStateFlow()

    suspend fun restorePreferences() {
        try {
            preferenceGate.withLock { loadPreferencesLocked() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 存储暂不可读时仍允许连接，下次保存前重新读取旧值。
        }
    }

    private suspend fun loadPreferencesLocked() {
        val storage = preferences ?: return
        if (preferencesLoaded) return
        val (default, devices) = withContext(Dispatchers.Default) { storage.load() }
        mutable.update { state ->
            state.copy(defaultPreference = default, devicePreferences = devices,
                nextPreference = devices[state.activeDeviceKey] ?: default)
        }
        preferencesLoaded = true
    }

    override suspend fun saveNextStart(value: StreamPreference) = save(mutable.value.activeDeviceKey, value)

    override suspend fun saveDevicePreference(key: String, value: StreamPreference) = save(key, value)

    private suspend fun save(key: String?, value: StreamPreference): StreamChangeResult = preferenceGate.withLock {
        StreamConfigurationPolicy.validate(value)?.let { return@withLock StreamChangeResult.Unsupported(it) }
        try {
            loadPreferencesLocked()
            val current = mutable.value
            if (value.revision != current.preferenceFor(key).revision)
                return@withLock StreamChangeResult.Failed("配置已更新，请重新选择")
            val next = value.copy(revision = value.revision + 1)
            // 页面关闭也要完成已接受的写入，并只更新偏好，保留并发的会话状态变化。
            withContext(NonCancellable) {
                val devices = if (key == null) current.devicePreferences else current.devicePreferences + (key to next)
                val default = if (key == null) next else current.defaultPreference
                preferences?.let { storage -> withContext(Dispatchers.Default) { storage.save(default, devices) } }
                mutable.update { state ->
                    state.copy(devicePreferences = devices, defaultPreference = default,
                        nextPreference = if (key == state.activeDeviceKey) next else state.nextPreference)
                }
            }
            StreamChangeResult.SavedForNextStart(next.revision)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            StreamChangeResult.Failed("无法保存本机串流偏好，请重试")
        }
    }

    override suspend fun changeCurrent(target: MediaTarget, value: StreamPreference): StreamChangeResult =
        StreamChangeResult.Unsupported(if (mutable.value.attempt?.target != target) "当前媒体目标已失效"
            else "当前会话不支持修改流配置，可保存用于下次连接")

    fun begin(authorization: MediaAuthorization): StreamStartAttempt {
        require(authorization.role == MediaRole.Client) { "流配置仅用于播放端启动" }
        while (true) {
            val current = mutable.value
            check(current.phase in listOf(StreamConfigurationPhase.Idle, StreamConfigurationPhase.Closed)) { "上一条媒体流尚未回收" }
            val key = StreamAttemptKey(authorization.sessionId, authorization.generation,
                (current.attempt?.attemptRevision ?: 0) + 1)
            val profile = if (authorization.source == MediaAuthorizationSource.Tailscale) TAILSCALE_IDENTITY else authorization.profileId
            val deviceKey = SavedDevice(authorization.peerDeviceId, "", profile).trustKey
            val preference = current.preferenceFor(deviceKey)
            val next = current.copy(activeDeviceKey = deviceKey, nextPreference = preference,
                submittedPreference = preference, attempt = key,
                phase = StreamConfigurationPhase.Starting, capability = waitingCapability(), confirmed = null, error = null,
                currentStream = null, currentChange = null, currentStreamRetired = false, startOptions = null, waitingBitrate = null)
            if (mutable.compareAndSet(current, next)) return StreamStartAttempt(key, requireNotNull(next.submittedPreference))
        }
    }

    /** 等候保存完成，在实际启动前核验最新选择，并返回与本次请求一致的参数。 */
    suspend fun selectForStart(key: StreamAttemptKey, value: StreamConfigurationCapability, display: StreamResolution? = null): StreamPreference? =
        preferenceGate.withLock { select(key, value, display) }

    fun capabilities(key: StreamAttemptKey, value: StreamConfigurationCapability, display: StreamResolution? = null): Boolean =
        select(key, value, display) != null

    private fun select(key: StreamAttemptKey, value: StreamConfigurationCapability, display: StreamResolution?): StreamPreference? {
        var selected: StreamPreference? = null
        val accepted = update(key) { current ->
            if (current.phase != StreamConfigurationPhase.Starting) return@update null
            val preference = StreamConfigurationPolicy.resolve(current.nextPreference, display, value)
            selected = preference
            val saved = preference.copy(codec = current.nextPreference.codec)
            current.copy(capability = value.copy(canChangeCurrent = false), submittedPreference = saved, nextPreference = saved)
        }
        return selected.takeIf { accepted }
    }

    fun submitted(key: StreamAttemptKey, target: MediaTarget, options: CurrentStreamOptions? = null): Boolean = update(key) { current ->
        if (current.phase != StreamConfigurationPhase.Starting || target.generation != key.authorizationGeneration) null
        else current.copy(attempt = current.attempt?.copy(target = target), phase = StreamConfigurationPhase.Submitted, startOptions = options)
    }

    fun streaming(key: StreamAttemptKey, target: MediaTarget): Boolean = update(key) { current ->
        if (current.currentStreamRetired || current.currentChange != null || current.attempt?.target != target || current.phase !in listOf(
                StreamConfigurationPhase.Submitted, StreamConfigurationPhase.StreamingUnconfirmed)) null
        else current.copy(phase = StreamConfigurationPhase.StreamingUnconfirmed)
    }

    fun failed(key: StreamAttemptKey, reason: String): Boolean = update(key) { current ->
        if (current.phase in listOf(StreamConfigurationPhase.Idle, StreamConfigurationPhase.Closed)) null
        else current.copy(phase = StreamConfigurationPhase.Failed, error = reason, confirmed = null, currentStreamRetired = true)
    }

    /** 仅在平台完成释放后调用；保留提交值供诊断，下一次 begin 推进独立代次。 */
    fun closed(key: StreamAttemptKey): Boolean = update(key) { current ->
        current.copy(phase = StreamConfigurationPhase.Closed, confirmed = null, currentStreamRetired = true)
    }

    fun attachCurrent(key: StreamAttemptKey, target: MediaTarget, streamRevision: ULong): Boolean = update(key) {
        CurrentStreamState.attach(it, key, target, streamRevision)
    }

    /** 平台提交初次启动时使用的完整options；只绑定一次，不从next偏好回读。 */
    fun bindCurrentOptions(key: StreamAttemptKey, options: CurrentStreamOptions, liveBitrate: Boolean = false): Boolean = update(key) {
        CurrentStreamState.bindOptions(it, key, options, liveBitrate)
    }

    fun beginChange(target: MediaTarget, value: StreamPreference?, requestId: String,
        expected: CurrentStreamAttachment? = null, displayId: String? = null): CurrentStreamSubmission? {
        while (true) {
            val current = mutable.value
            if (expected != null && current.currentStream != expected) return null
            val (next, submission) = CurrentStreamState.begin(current, target, value, requestId, displayId) ?: return null
            if (mutable.compareAndSet(current, next)) return submission
        }
    }

    internal fun acceptedWaitingBitrate(key: CurrentStreamKey, value: StreamPreference): Boolean = update(key.attempt) { state ->
        val stream = state.currentStream
        if (state.currentStreamRetired || state.attempt?.target != key.target || state.currentChange?.pending == true ||
            (stream != null && stream.streamRevision != key.fromStreamRevision)) return@update null
        state.copy(waitingBitrate = value, currentStream = stream?.copy(
            options = stream.options?.copy(bitrateKbps = value.bitrateKbps.toUInt()), qualityPreset = value.qualityPreset))
    }

    internal fun acceptedLiveBitrate(expected: CurrentStreamAttachment, options: CurrentStreamOptions, preset: String?): Boolean =
        update(expected.attempt) { state ->
            val stream = state.currentStream ?: return@update null
            if (state.currentStreamRetired || stream.target != expected.target || stream.streamRevision != expected.streamRevision ||
                stream.options != expected.options || state.currentChange?.pending == true) null
            else state.copy(currentStream = stream.copy(options = options, qualityPreset = preset), currentChange = null)
        }

    fun publishDisplays(key: StreamAttemptKey, target: MediaTarget, displays: SessionDisplays): Boolean = update(key) { state ->
        val stream = state.currentStream ?: return@update null
        if (state.currentStreamRetired || stream.target != target) null else state.copy(
            currentStream = stream.copy(displays = displays),
            nextPreference = StreamConfigurationPolicy.resolve(state.nextPreference,
                StreamResolution(displays.active.width, displays.active.height), state.capability),
        )
    }

    fun observeChange(key: CurrentStreamKey, status: CurrentStreamStatus): Boolean = update(key.attempt) {
        CurrentStreamState.observe(it, key, status)
    }

    /** 本地传输失败单独记录；不会制造引擎的Applied/Stopped回执。 */
    fun failCurrentChange(key: CurrentStreamKey, reason: String, retired: Boolean): Boolean = update(key.attempt) { state ->
        val change = state.currentChange
        if (change == null || change.submission.key != key || !change.pending) null
        else state.copy(currentChange = change.copy(localFailure = reason),
            currentStreamRetired = state.currentStreamRetired || retired)
    }

    fun currentStopFailed(key: CurrentStreamKey): Boolean = update(key.attempt) { state ->
        val change = state.currentChange
        if (change == null || !state.currentStreamRetired || change.submission.key != key) null
        else state.copy(currentChange = change.copy(localFailure = "停止请求尚未确认，请重试停止以完成资源回收"))
    }

    fun retireCurrent(key: StreamAttemptKey) {
        update(key) { CurrentStreamState.retire(it, key) }
    }

    private fun update(key: StreamAttemptKey, transform: (StreamConfigurationState) -> StreamConfigurationState?): Boolean {
        while (true) {
            val current = mutable.value
            val active = current.attempt ?: return false
            if (current.phase == StreamConfigurationPhase.Closed || active.sessionId != key.sessionId ||
                active.authorizationGeneration != key.authorizationGeneration || active.attemptRevision != key.attemptRevision ||
                (key.target != null && key.target != active.target)) return false
            val next = transform(current) ?: return false
            if (mutable.compareAndSet(current, next)) return true
        }
    }

    private companion object {
        fun waitingCapability() = StreamConfigurationCapability(canConfigureNextStart = true,
            reason = "连接时核验双方能力")
    }
}
