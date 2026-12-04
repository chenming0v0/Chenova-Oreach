// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class MediaStore(private val engine: EnginePort, private val scope: CoroutineScope, private val port: MediaPlatformPort? = null) {
    val streamConfigurations = StreamConfigurationStore(port?.streamConfigurationPort)
    private val mutable = MutableStateFlow(MediaUiState(platform = port?.state?.value ?: MediaPlatformState(),
        streamConfiguration = streamConfigurations.state.value))
    val state = mutable.asStateFlow()
    private var starting: Job? = null
    private var stopping: Job? = null
    private var after: ULong = 0u
    private var retirementRetryTicks = 0
    private val reads = Mutex()
    private val controls = Mutex()
    internal val platformState: MediaPlatformState get() = port?.state?.value ?: MediaPlatformState()
    fun available(role: MediaRole) = platformState.available(role)

    suspend fun observe(): Unit = coroutineScope {
        launch { streamConfigurations.state.collect { value -> mutable.value = mutable.value.copy(streamConfiguration = value) } }
        port?.let { platform -> launch { platform.state.collect { value -> mutable.value = mutable.value.copy(platform = value) } } }
        while (true) {
            delay(250)
            // 停止失败后仍由应用继续回收；权限等待阶段也可能没有媒体 target。
            if (mutable.value.stopping && mutable.value.retainsResources) {
                if (!mutable.value.stopBusy && ++retirementRetryTicks >= 4) stop()
            } else if (mutable.value.target != null) {
                try {
                    refresh()
                    if (mutable.value.phase in listOf(MediaPhase.Stopping, MediaPhase.Closed) || mutable.value.notice != null) stop()
                } catch (cancelled: CancellationException) { throw cancelled
                } catch (error: Exception) { fail(error); stop() }
            }
        }
    }

    /** 仅由已核对显式请求/批准上下文的ConnectionStore调用。 */
    internal fun authorized(value: MediaAuthorization) {
        val current = mutable.value
        if (current.authorization != null) {
            // Tailnet保活会更新展示期限；同一批准只交接一次，真正有效性由Rust lease核验。
            val same = current.authorization == value || (value.source == MediaAuthorizationSource.Tailscale &&
                current.authorization == value.copy(expiresAt = current.authorization.expiresAt))
            if (!same || current.stopping) throw InputFailure("busy")
            return
        }
        val platform = port ?: throw InputFailure("unsupported")
        if (!available(value.role)) throw InputFailure("unsupported")
        after = 0u
        mutable.value = MediaUiState(authorization = value, phase = MediaPhase.Authorized, platform = platform.state.value,
            streamConfiguration = streamConfigurations.state.value)
        starting = scope.launch {
            try {
                if (mutable.value.stopping) return@launch
                mutable.value = mutable.value.copy(phase = MediaPhase.AwaitingPermission)
                // 平台在取消时也必须交还已接受操作的编号，供停止路径完成回收。
                val accepted = platform.start(value)
                mutable.value = mutable.value.acceptOperation(parseObject(accepted))
                if (!mutable.value.stopping) refresh()
            } catch (timeout: TimeoutCancellationException) { fail(InputFailure("timeout")); stop()
            } catch (cancelled: CancellationException) {
                stop(); throw cancelled
            } catch (error: Exception) { fail(error); stop() }
        }
    }

    /** 新的显式连接已通过前置校验；只清理已释放会话的错误，保留流配置诊断。 */
    internal fun prepareNextStart() {
        val current = mutable.value
        check(!current.retainsResources)
        mutable.value = current.copy(notice = null)
    }

    fun detach() {
        val auth = mutable.value.authorization
        if (auth != null) mutable.value = mutable.value.copy(stopping = true, phase = MediaPhase.Stopping)
        port?.onUiDetached(auth)
    }

    fun updateAccount(account: AccountState) {
        val auth = mutable.value.authorization ?: return
        if (!account.loaded || auth.source == MediaAuthorizationSource.Tailscale) return
        val profile = account.controls[auth.profileId]
        val session = profile?.sessions?.firstOrNull { it.id == auth.sessionId }
        if (account.identities.none { it.id == auth.profileId && it.validAt(account.now) } || profile?.usableAt(account.now) != true ||
            (session != null && (!session.activeAt(account.now) || session.grant != SessionPurpose.RemoteControl.wire))) stop()
    }

    /** 先并发取消等待，再join；不能把interrupt排在start或快照锁后面。 */
    fun stop() {
        if (!mutable.value.retainsResources || stopping?.isActive == true) return
        retirementRetryTicks = 0
        mutable.value = mutable.value.copy(stopping = true, stopBusy = true, phase = MediaPhase.Stopping,
            platform = mutable.value.platform.copy(pairingPin = null, inputEnabled = false))
        stopping = scope.launch {
            try { retire() } catch (timeout: TimeoutCancellationException) { fail(InputFailure("timeout")) } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) { fail(error) } finally { mutable.value = mutable.value.copy(stopBusy = false) }
        }
    }

    private suspend fun retire() {
        val auth = mutable.value.authorization ?: return
        val platform = port ?: throw InputFailure("unsupported")
        // 一条取消失败也要尝试另一条，避免仍有权限窗口或控制面审批占用。
        val failures = supervisorScope {
            listOf(async { runCatching { platform.interrupt(auth) } }, async { runCatching {
                if (auth.source == MediaAuthorizationSource.Tailscale) {
                    val closed = readTailnetMediaSession(call("tailnet_media", buildJsonObject {
                        put("op", "cancel"); put("session_id", auth.sessionId)
                    }))
                    if (closed.sessionId != auth.sessionId || closed.routeId != auth.routeId || closed.peerId != auth.peerDeviceId ||
                        closed.role != auth.role || !closed.terminal) throw InputFailure("source_mismatch")
                } else if (call("disconnect").text("status") != "idle") throw InputFailure("invalid_response")
            } }).map { it.await() }
        }
        // 取消报错不能截断本地停止和释放；协程取消仍交给上层处理。
        currentCoroutineContext().ensureActive()
        failures.firstOrNull { it.isFailure }?.exceptionOrNull()?.let(::fail)
        withTimeout(20_000) { starting?.join() }
        val target = mutable.value.target
        if (target != null) {
            val accepted = call("media.stop", target.payload())
            mutable.value = mutable.value.acceptOperation(accepted)
            withTimeout(20_000) {
                while (true) {
                    val snapshot = call("media.snapshot", target.payload())
                    mutable.value = mutable.value.snapshot(snapshot)
                    if (mutable.value.phase == MediaPhase.Closed) break
                    val op = snapshot["operation"] as? JsonObject
                    if (op?.text("kind") == "stop" && op.text("state") == "failed") throw InputFailure("busy")
                    delay(50)
                }
            }
        }
        controls.withLock { platform.release(auth) }
        // 控制连接取消失败时保留授权，下一轮继续完成收尾，禁止提前复用会话。
        failures.firstOrNull { it.isFailure }?.exceptionOrNull()?.let { throw it }
        mutable.value = MediaUiState(phase = MediaPhase.Closed, notice = mutable.value.notice, platform = platform.state.value,
            streamConfiguration = streamConfigurations.state.value)
    }

    internal suspend fun refresh() = reads.withLock {
        val target = mutable.value.target ?: return@withLock
        val auth = mutable.value.authorization ?: return@withLock
        try {
            val snapshot = call("media.snapshot", target.payload())
            if (mutable.value.authorization != auth) return@withLock
            mutable.value = mutable.value.snapshot(snapshot)
            val page = call("media.events", buildJsonObject {
                put("schema_version", 1); put("after_seq", JsonPrimitive(after)); put("max", 128)
            })
            if (mutable.value.authorization != auth) return@withLock
            page.mediaVersion()
            val next = page.mediaNumber("next_after_seq")
            if (next < after || next > page.mediaNumber("latest_seq")) throw InputFailure("invalid_response")
            // gap后重新读当前唯一活动快照；游标始终用本批next，不能越过未读事件。
            if (page.flag("gap")) {
                val recovered = call("media.snapshot", target.payload())
                if (mutable.value.authorization != auth) return@withLock
                mutable.value = mutable.value.snapshot(recovered)
            }
            for (entry in page["events"] as? JsonArray ?: throw InputFailure("invalid_response")) {
                val event = entry as? JsonObject ?: throw InputFailure("invalid_response")
                val seq = event.mediaNumber("seq", true)
                if (seq > next) throw InputFailure("invalid_response")
                if (seq > after) mutable.value = mutable.value.event(event)
            }
            after = next
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: Exception) {
            // 释放不等待轮询；旧请求的异常也必须留在原授权内，不能停止后来的会话。
            if (mutable.value.authorization == auth) throw error
        }
    }

    fun setVolume(percent: Int) = control(presentation = true) { platform, target ->
        if (!mutable.value.platform.volumeAvailable || percent !in 0..100) throw InputFailure("unsupported")
        platform.setVolume(target, percent)
    }
    fun setInputEnabled(enabled: Boolean) = control { platform, target ->
        if (!mutable.value.platform.inputAvailable) throw InputFailure("unsupported")
        platform.setInputEnabled(target, enabled)
    }
    fun setFullscreen(enabled: Boolean) = control(presentation = true) { platform, target ->
        if (!mutable.value.platform.fullscreenAvailable) throw InputFailure("unsupported")
        platform.setFullscreen(target, enabled)
    }
    private fun control(presentation: Boolean = false, action: suspend (MediaPlatformPort, MediaTarget) -> Unit) {
        val platform = port ?: return
        val target = mutable.value.target ?: return
        val permitted = if (presentation) mutable.value.canPresent else mutable.value.canControl
        if (!permitted) return
        scope.launch { controls.withLock {
            val stillPermitted = if (presentation) mutable.value.canPresent else mutable.value.canControl
            if (!stillPermitted || mutable.value.target != target) return@withLock
            try { action(platform, target) } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) { fail(error); stop() }
        } }
    }
    private fun fail(error: Throwable) {
        val current = mutable.value
        // 自动回收时保留导致连接失败的原始错误，避免被稍后的 busy 覆盖。
        if (current.stopping && current.notice != null) return
        mutable.value = current.copy(notice = noticeFor(error),
            phase = if (current.stopping) MediaPhase.Stopping else current.phase)
    }
    private suspend fun call(operation: String, payload: JsonObject = buildJsonObject {}) = parseObject(engine.request(operation, payload.toString()))
}
