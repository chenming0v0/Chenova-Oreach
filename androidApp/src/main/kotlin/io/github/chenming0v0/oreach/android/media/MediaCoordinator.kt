// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import io.github.chenming0v0.oreach.domain.MediaAuthorization
import io.github.chenming0v0.oreach.domain.MediaRole
import io.github.chenming0v0.oreach.domain.MediaTarget
import io.github.chenming0v0.oreach.domain.StreamStartAttempt
import io.github.chenming0v0.oreach.domain.StreamConfigurationOwner
import io.github.chenming0v0.oreach.domain.CurrentStreamOptions
import io.github.chenming0v0.oreach.domain.CurrentStreamTransport
import android.view.Surface
import io.github.chenming0v0.oreach.media.client.NativeBridge
import io.github.chenming0v0.oreach.android.NativeEnginePort
import io.github.chenming0v0.oreach.android.diagnostics.AndroidDiagnostics
import io.github.chenming0v0.oreach.android.diagnostics.diagnosticCode
import io.github.chenming0v0.oreach.android.diagnostics.diagnosticFailure
import io.github.chenming0v0.oreach.android.media.client.ClientSurfaceSession
import io.github.chenming0v0.oreach.android.media.host.HostCaptureBridge
import io.github.chenming0v0.oreach.android.media.host.ProjectionService
import io.github.chenming0v0.oreach.android.service.SessionController
import io.github.chenming0v0.oreach.ffi.MediaAuthorizationPhase
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** Application 所有者：系统回调只失效/投递，join 均在 IO 协程执行。 */
class MediaCoordinator(
    private val native: NativeEnginePort,
    private val bindings: MediaBindings,
    private val diagnostics: AndroidDiagnostics,
    streamConfigurationOwner: StreamConfigurationOwner,
    private val sessions: () -> SessionController,
) : ClientSurfaceSession, ProjectionService.Callbacks {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutable = MutableStateFlow(MediaUiState())
    val state = mutable.asStateFlow()
    internal val streamConfiguration = AndroidStreamConfiguration(owner = streamConfigurationOwner)
    internal val currentStreamConfiguration = AndroidCurrentStreamConfiguration(streamConfiguration.owner,
        object : CurrentStreamTransport {
            override suspend fun request(operation: String, payload: String): String = when (operation) {
                "media.input" -> {
                    val key = requireNotNull(streamConfiguration.owner.streamConfiguration.value.currentChange).submission.key
                    productionInput.releaseForChange(key) {
                        val raw = native.request(operation, payload)
                        val response = JSONObject(raw)
                        check(response.getInt("schema_version") == 1 && response.getInt("accepted_count") == 1) { "输入释放未被完整接收" }
                        raw
                    }
                }
                "media.stop" -> productionInput.serialized { native.request(operation, payload) }
                else -> native.request(operation, payload)
            }
        }, enabled = true, onDisplayChanged = { target, display ->
            mutable.update { current ->
                check(current.mediaId.toULong() == target.mediaId && current.generation.toULong() == target.generation &&
                    current.active && current.phase != "stopping")
                current.copy(remoteWidth = display.width, remoteHeight = display.height)
            }
        })
    @Volatile private var streamAttempt: StreamStartAttempt? = null
    val objects = PlatformObjects(native)
    private val gate = Mutex()
    private val stopGate = Mutex()
    private val epoch = AtomicLong()
    private val sessionsCreated = AtomicLong()
    private val stopLogged = java.util.concurrent.atomic.AtomicBoolean()
    @Volatile private var sessionStartedNanos = 0L
    @Volatile private var sessionSerial = 0L
    private var lastMediaStatus: Pair<String, String?>? = null
    private val productionInput: AndroidProductionInput = AndroidProductionInput(
        barrier = { currentStreamConfiguration.controller.inputBarrier },
        current = { state.value.let { value -> value.mediaId.takeIf { it != 0L }?.let {
            MediaTarget(it.toULong(), value.generation.toULong())
        } } },
        active = { !cancelled && !streamConfiguration.owner.streamConfiguration.value.currentStreamRetired },
        changing = { streamConfiguration.owner.streamConfiguration.value.let { value ->
            value.currentChange?.takeIf { it.pending && !value.currentStreamRetired }?.submission?.key
        } },
    )
    val inputEnabled: Boolean get() = productionInput.enabled
    private var accepted = CompletableDeferred<String>()
    private val inputQueue = AndroidInputQueue()
    private var lease: NativeEnginePort.Lease? = null
    @Volatile private var authorization: ULong? = null
    @Volatile private var capture: HostCaptureBridge? = null
    private val surfaceMonitor = Any()
    @Volatile private var surface = 0L
    private var audioSurface: Surface? = null
    @Volatile private var cancelled = false
    private var foreground = false
    private var audio = false
    private var allowInput = false
    private var captureNotice: String? = null
    private var inputNotice: String? = null
    private var polling: Job? = null
    internal val playbackVolume = ClientPlaybackVolume({ state.value }) { target ->
        val id = authorization
        val auth = state.value.authorization
        !cancelled && !streamConfiguration.owner.streamConfiguration.value.currentStreamRetired &&
            id != null && auth != null && bindings.clientPlaybackAuthorized(id, auth, target)
    }

    init { scope.launch {
        while (isActive) {
            val queued = inputQueue.take()
            val batch = queued.batch
            val request = JSONObject(batch)
            val current = state.value
            if (cancelled || request.getLong("media_id") != current.mediaId || request.getLong("generation") != current.generation) continue
            try {
                productionInput.send(queued.ticket) {
                    val accepted = JSONObject(native.request("media.input", batch))
                    check(accepted.getInt("accepted_count") == request.getJSONArray("events").length()) { "输入未能完整发送" }
                }
            } catch (failure: CancellationException) { throw failure } catch (failure: Exception) {
                if (!cancelled && state.value.mediaId == current.mediaId && state.value.generation == current.generation) { fail(failure); stop("input_failed") }
            }
        }
    } }
    fun refreshIdentity() = scope.launch {
        runCatching { JSONObject(native.request("info", "{}")) }.onSuccess { info ->
            mutable.update { it.copy(identity = info.optString("public_key"), detail = "本机设备 ${info.optString("device_id")}") }
        }.onFailure(::fail)
    }
    fun enqueueInput(batch: String) {
        if (cancelled) return
        val request = JSONObject(batch)
        val target = MediaTarget(request.getString("media_id").toULong(), request.getString("generation").toULong())
        val events = request.getJSONArray("events")
        val releaseOnly = (0 until events.length()).all { events.getJSONObject(it).getString("kind") == "release_all" }
        val positionOnly = events.length() == 1 && events.getJSONObject(0).getString("kind") == "mouse_virtual"
        val ticket = productionInput.capture(target, releaseOnly) ?: return
        if (!inputQueue.offer(AndroidInputQueue.Entry(batch, ticket, positionOnly))) {
            fail(IllegalStateException("queue_full: 输入队列已满，会话正在停止以释放按下状态"))
            stop("input_queue_full")
        }
    }
    /** shared传入的描述仍须由Rust核对同Engine的活引用，不能直接成为授权。 */
    suspend fun begin(auth: MediaAuthorization, attempt: StreamStartAttempt? = null, isCancelled: () -> Boolean = { false }): String = withContext(Dispatchers.IO) {
        val result = gate.withLock {
            check(lease == null && capture == null) { "busy: 请先停止并回收上次会话" }
            check(!isCancelled()) { "cancelled: 远控会话已失效" }
            check((auth.role == MediaRole.Client) == (attempt != null)) { "缺少本次启动配置" }
            streamAttempt = attempt
            val ticket = epoch.get()
            sessionSerial = sessionsCreated.incrementAndGet()
            sessionStartedNanos = System.nanoTime()
            stopLogged.set(false)
            lastMediaStatus = null
            cancelled = false; audio = false; allowInput = false; captureNotice = null; inputNotice = null; productionInput.reset()
            diagnostics.record("remote.media.begin session=$sessionSerial role=${auth.role.name.lowercase()} source=${auth.source.name.lowercase()}")
            accepted = CompletableDeferred()
            mutable.value = MediaUiState(authorization = auth, host = auth.role == MediaRole.Host, peer = auth.peerDeviceId,
                phase = "authorizing", detail = "正在准备远控线路")
            try {
                lease = native.retain()
                bindings.configure()
                sessions().holdMedia(); foreground = true
                check(ticket == epoch.get() && !isCancelled()) { "cancelled: 媒体启动已取消" }
                authorization = bindings.takeRoute(auth)
                if (ticket != epoch.get() || isCancelled()) { bindings.cancel(requireNotNull(authorization)); error("cancelled: 媒体启动已取消") }
                polling = scope.launch { poll(ticket, attempt) }
            } catch (failure: Exception) { fail(failure, attempt); stop("media_start_failed"); throw failure }
            accepted
        }
        result.await()
    }
    suspend fun configureCapture(expected: MediaAuthorization, systemAudio: Boolean, input: Boolean, audioPermissionDenied: Boolean = false) = withContext(Dispatchers.IO) { gate.withLock {
        check(state.value.authorization == expected && state.value.phase == "awaiting_permission" && !cancelled) { "cancelled: 录屏请求已失效" }
        check(bindings.authorized(requireNotNull(authorization), 0, 0)) { "cancelled: 录屏会话已失效" }
        audio = systemAudio; allowInput = input
        captureNotice = if (audioPermissionDenied) "录音权限未授予，本次继续共享画面，系统音频静音。" else null
        if (captureNotice != null) mutable.update { it.copy(detail = captureNotice!!) }
    } }
    internal fun blockInput() { productionInput.setEnabled(false) }
    internal fun setPipInputBlocked(blocked: Boolean) { productionInput.setBlocked(blocked) }

    suspend fun enableInput(enabled: Boolean) {
        if (enabled) {
            if (!cancelled && !streamConfiguration.owner.streamConfiguration.value.currentStreamRetired)
                productionInput.setEnabled(true)
            return
        }
        blockInput()
        val value = state.value
        if (value.mediaId != 0L) {
            val inputTarget = MediaTarget(value.mediaId.toULong(), value.generation.toULong())
            val batch = JSONObject(target(value.mediaId, value.generation)).put("events", org.json.JSONArray()
                .put(JSONObject().put("kind", "release_all"))).toString()
            productionInput.release(inputTarget) {
                val response = JSONObject(native.request("media.input", batch))
                check(response.getInt("accepted_count") == 1) { "无法释放输入状态" }
            }
        }
    }

    private suspend fun poll(ticket: Long, attempt: StreamStartAttempt?) {
        var pollStartedNanos = System.nanoTime()
        try {
            while (ticket == epoch.get()) {
                val id = authorization ?: return
                val view = bindings.status(id)
                mutable.update { it.copy(invitation = view.invitation.orEmpty()) }
                if (state.value.mediaId == 0L) {
                    if (state.value.host && state.value.phase == "awaiting_permission") {
                        pollStartedNanos = System.nanoTime()
                    } else if ((System.nanoTime() - pollStartedNanos) > 75_000_000_000L) {
                        error("timeout: 建立媒体连接超时，请重试")
                    }
                }
                when (view.phase) {
                    MediaAuthorizationPhase.FAILED -> error(view.failure ?: "媒体认证失败")
                    MediaAuthorizationPhase.CANCELLED -> error("cancelled: 媒体认证已取消")
                    MediaAuthorizationPhase.READY -> {
                        if (state.value.mediaId == 0L) {
                            if (state.value.host) {
                                if (capture == null) mutable.update { it.copy(phase = "awaiting_permission",
                                    detail = captureNotice ?: "身份已验证，请授权本次屏幕共享") }
                                else startIfReady()
                            } else if (surface != 0L) startIfReady()
                            else mutable.update { it.copy(phase = "awaiting_surface", detail = "身份已验证，正在准备画面") }
                        }
                    }
                    else -> if (state.value.mediaId == 0L) mutable.update { it.copy(phase = view.phase.name.lowercase(), detail = "正在与设备建立加密连接") }
                }
                if (state.value.mediaId != 0L) refreshSnapshot(attempt)
                delay(250)
            }
        } catch (failure: CancellationException) { throw failure } catch (failure: Exception) {
            if (ticket == epoch.get()) { fail(failure, attempt); stop("media_poll_failed") }
        }
    }
    private suspend fun startIfReady() = gate.withLock {
        if (cancelled || state.value.mediaId != 0L) return@withLock
        val id = authorization ?: return@withLock
        if (bindings.status(id).phase != MediaAuthorizationPhase.READY) return@withLock
        val host = state.value.host
        if (host && capture == null || !host && surface == 0L) return@withLock
        val options = if (!host) {
            val offer = JSONObject(bindings.offer())
            check(offer.getString("session_id") == state.value.authorization?.sessionId &&
                offer.getString("generation").toULong() == state.value.authorization?.generation) { "可信画面offer上下文不匹配" }
            val nativeClient = JSONObject(native.request("media.capabilities", "{\"schema_version\":1}")).getJSONObject("client")
            val preference = streamConfiguration.validate(requireNotNull(streamAttempt), offer, nativeClient)
            val display = offer.optJSONObject("display")
            val width = display?.optInt("width")?.takeIf { it in 1..32767 }
            val height = display?.optInt("height")?.takeIf { it in 1..32767 }
            mutable.update { it.copy(input = inputCapabilities(offer), remoteWidth = width, remoteHeight = height) }
            val modes = offer.getJSONObject("audio").getJSONArray("modes")
            audio = (0 until modes.length()).any { modes.getString(it) == "stereo" }
            streamOptions(preference, audio)
        } else hostOptions(state.value.captureId, audio, allowInput)
        if (!host) currentStreamConfiguration.submitted(requireNotNull(streamAttempt), options)
        val raw = bindings.startMedia(id, options, if (host) null else surface)
        val operation = JSONObject(raw)
        val notices = listOfNotNull(captureNotice, inputNotice).joinToString(" ")
        val target = MediaTarget(operation.getString("media_id").toULong(), operation.getString("generation").toULong())
        mutable.update { it.copy(mediaId = target.mediaId.toLong(), generation = target.generation.toLong(),
            phase = if (host) "preparing_host" else "pairing",
            detail = if (notices.isEmpty()) "正在准备加密媒体连接。" else "$notices 正在准备加密媒体连接。") }
        diagnostics.record("remote.media.started session=$sessionSerial role=${if (host) "host" else "client"}")
        accepted.complete(raw)
        if (!host) {
            check(streamConfiguration.owner.submitted(requireNotNull(streamAttempt).key, target, CurrentStreamOptions.parse(options))) { "启动配置回执已失效" }
            playbackVolume.bind(requireNotNull(state.value.authorization), target)
        }
    }
    private suspend fun refreshSnapshot(attempt: StreamStartAttempt?) {
        val state = state.value
        val raw = native.request("media.snapshot", target(state.mediaId, state.generation))
        if (cancelled) return
        val value = JSONObject(raw); val stats = value.getJSONObject("statistics")
        val reception = stats.optJSONObject("reception")
        val phase = value.getString("phase")
        val presented = stats.getLong("frames_presented")
        val failure = value.optJSONObject("error")
        if (diagnostics.state.value.enabled) {
            val code = diagnosticCode(failure?.optString("code"))
            val status = phase to code
            if (status != lastMediaStatus) {
                lastMediaStatus = status
                diagnostics.record("remote.media.status session=$sessionSerial phase=${diagnosticCode(phase) ?: "unknown"} code=${code ?: "none"} frames=$presented",
                    durable = failure != null || phase == "closed" || phase == "failed")
            }
            if (state.presented == 0L && presented > 0L) {
                diagnostics.record("remote.media.first_frame session=$sessionSerial width=${state.remoteWidth} height=${state.remoteHeight}")
            }
        }
        mutable.update { if (cancelled || it.mediaId != state.mediaId || it.generation != state.generation) it else it.copy(phase = phase, snapshot = raw,
            presented = presented, audioPlayed = stats.getLong("audio_frames_played"),
            supportsLocalCursor = reception?.optBoolean("local_cursor") == true,
            videoWidth = reception?.optInt("width")?.takeIf { it in 1..32767 },
            videoHeight = reception?.optInt("height")?.takeIf { it in 1..32767 },
            audioCaptured = stats.getLong("audio_frames_captured"), audioSource = stats.optString("audio_source", "none"),
            codec = (if (it.host) stats.optString("encoder_name") else stats.optString("decoder_name")),
            detail = failure?.optString("detail") ?: it.detail) }
        if (attempt != null && this.state.value.authorization == state.authorization) {
            if (failure != null) streamConfiguration.owner.failed(attempt.key, failure.optString("detail", "媒体运行失败"))
            else if (phase == "streaming" && presented > 0 &&
                !stats.isNull("last_presented_monotonic_us")) {
                val target = MediaTarget(state.mediaId.toULong(), state.generation.toULong())
                if (streamConfiguration.owner.streaming(attempt.key, target))
                    currentStreamConfiguration.streaming(attempt, target)
            }
        }
        if (phase == "closed" && this.state.value.mediaId == state.mediaId) stop("native_media_closed")
    }
    fun projectionCallbacks(): ProjectionService.Callbacks {
        val serial = sessionSerial
        return object : ProjectionService.Callbacks {
            override fun onAuthorized(bridge: HostCaptureBridge) {
                if (serial == sessionSerial && !cancelled) acceptProjection(bridge, serial)
                else scope.launch { bridge.stopAndJoin() }
            }
            override fun isSessionAuthorized(bridge: HostCaptureBridge, mediaId: Long, generation: Long) =
                serial == sessionSerial && this@MediaCoordinator.isSessionAuthorized(bridge, mediaId, generation)
            override fun onRevoked(bridge: HostCaptureBridge, reason: String) {
                if (serial == sessionSerial) this@MediaCoordinator.onRevoked(bridge, reason)
            }
            override fun onFailure(code: String, detail: String) {
                if (serial == sessionSerial && !cancelled) this@MediaCoordinator.onFailure(code, detail)
            }
            override fun onInputMappingChanged(bridge: HostCaptureBridge, available: Boolean, detail: String) {
                if (serial == sessionSerial && !cancelled) this@MediaCoordinator.onInputMappingChanged(bridge, available, detail)
            }
        }
    }
    override fun onAuthorized(bridge: HostCaptureBridge) = acceptProjection(bridge, sessionSerial)
    private fun acceptProjection(bridge: HostCaptureBridge, serial: Long) {
        scope.launch {
            try { gate.withLock {
                check(serial == sessionSerial && !cancelled && state.value.phase == "awaiting_permission") { "cancelled: 本次录屏授权已取消" }
                check(bindings.authorized(requireNotNull(authorization), 0, 0)) { "cancelled: 录屏会话已失效" }
                capture = bridge
                val captureId = objects.capture(bridge)
                mutable.update { it.copy(captureId = captureId) }
                audio = bridge.prepareAudio(audio)
            }; startIfReady() }
            catch (failure: Exception) {
                if (capture === bridge) { fail(failure); stop() }
                else bridge.stopAndJoin()
            }
        }
    }
    override fun isSessionAuthorized(bridge: HostCaptureBridge, mediaId: Long, generation: Long): Boolean {
        val id = authorization ?: return false
        return !cancelled && capture === bridge && runCatching { bindings.authorized(id, mediaId, generation) }.getOrDefault(false)
    }
    override fun onRevoked(bridge: HostCaptureBridge, reason: String) {
        if (capture !== bridge) return
        cancelled = true
        val id = state.value.captureId
        if (id != 0L) runCatching { objects.remove(id) }.onFailure(::fail)
        mutable.update { it.copy(detail = "共享已停止（$reason），重新连接需要再次授权") }
        stop()
    }
    override fun onFailure(code: String, detail: String) { mutable.update { it.copy(phase = code, detail = detail, failure = "$code: $detail") }; stop() }
    override fun onInputMappingChanged(bridge: HostCaptureBridge, available: Boolean, detail: String) {
        if (capture != null && capture !== bridge) return
        inputNotice = detail
        mutable.update { it.copy(detail = listOfNotNull(captureNotice, inputNotice).joinToString(" ")) }
    }
    override fun registerSurface(surface: Surface): Long = registerSurfaceFor(requireNotNull(state.value.authorization), surface)
    internal fun registerSurfaceFor(auth: MediaAuthorization, value: Surface): Long = synchronized(surfaceMonitor) {
        check(!cancelled && state.value.authorization == auth) { "cancelled: 媒体授权已停止" }
        check(surface == 0L) { "busy: 上一画面尚未完成注销" }
        objects.surface(value).also { id ->
            try {
                playbackVolume.register(auth, id, value)
                surface = id; audioSurface = value
                NativeBridge.bindStreamAudio(value, object : NativeBridge.StreamAudioBinding {
                    private var attached = false
                    @Volatile private var percent = 100
                    override fun reattach() = synchronized(surfaceMonitor) {
                        check(!cancelled && !streamConfiguration.owner.streamConfiguration.value.currentStreamRetired &&
                            surface == id && audioSurface === value && state.value.authorization == auth)
                        if (attached) {
                            val current = state.value
                            check(current.mediaId != 0L)
                            playbackVolume.reattach(auth, id, value, MediaTarget(current.mediaId.toULong(), current.generation.toULong()))
                        }
                        attached = true
                    }
                    override fun volume(): Int = percent
                    override fun rememberVolume(value: Int) { percent = value }
                })
            } catch (failure: Exception) {
                NativeBridge.unbindStreamAudio(value); audioSurface = null; surface = 0
                playbackVolume.clear(id); objects.remove(id); throw failure
            }
        }
    }
    override fun unregisterSurface(id: Long): Boolean = synchronized(surfaceMonitor) {
        if (surface == id) { audioSurface?.let(NativeBridge::unbindStreamAudio); audioSurface = null }
        playbackVolume.clear(id)
        objects.remove(id)
    }
    override fun interruptForSurfaceLoss(id: Long) { if (surface == id) stop("surface_lost") }
    override suspend fun stopAndAwaitClosed(id: Long) { if (objects.contains(id)) stopAndAwait("surface_released") }
    override suspend fun connectSurface(id: Long) { if (surface == id) startIfReady() }
    override fun surfaceFailure(error: Throwable) { fail(error); stop("surface_failed") }

    private fun logStop(reason: String) {
        val current = state.value
        if (current.authorization != null && stopLogged.compareAndSet(false, true)) {
            val durationMs = (System.nanoTime() - sessionStartedNanos) / 1_000_000
            diagnostics.record("remote.media.stop session=$sessionSerial media_id=${current.mediaId} generation=${current.generation} reason=$reason phase=${current.phase} frames=${current.presented} duration_ms=$durationMs", durable = true)
        }
    }

    fun stop(reason: String = "platform_interrupt") {
        logStop(reason)
        val serial = sessionSerial
        val attempt = streamAttempt
        currentStreamConfiguration.retire(streamAttempt)
        cancelled = true; blockInput(); epoch.incrementAndGet()
        synchronized(surfaceMonitor) { playbackVolume.clear() }
        accepted.completeExceptionally(CancellationException("媒体启动已取消"))
        authorization?.let { id -> scope.launch {
            runCatching { bindings.cancel(id) }.onFailure { if (serial == sessionSerial) fail(it, attempt) }
        } }
        scope.launch { runCatching { cleanup(serial) }.onFailure { if (serial == sessionSerial) fail(it, attempt) } }
    }
    suspend fun stopAndAwait(reason: String = "platform_release") {
        logStop(reason)
        val serial = sessionSerial
        currentStreamConfiguration.retire(streamAttempt)
        cancelled = true; blockInput(); epoch.incrementAndGet()
        synchronized(surfaceMonitor) { playbackVolume.clear() }
        accepted.completeExceptionally(CancellationException("媒体启动已取消"))
        authorization?.let { bindings.cancel(it) }
        cleanup(serial)
    }
    private suspend fun cleanup(serial: Long) = withContext(Dispatchers.IO + NonCancellable) {
        stopGate.withLock { gate.withLock cleanup@{
            if (serial != sessionSerial) return@cleanup
            polling?.cancel(); polling = null
            val before = state.value
            if (lease == null && capture == null) { mutable.update { it.copy(phase = "closed") }; return@cleanup }
            mutable.update { it.copy(phase = "stopping") }
            try {
                capture?.interrupt()
                if (before.captureId != 0L) runCatching { objects.remove(before.captureId) }
                if (before.mediaId != 0L) {
                    runCatching {
                        productionInput.serialized { native.request("media.stop", target(before.mediaId, before.generation)) }
                        withTimeout(20_000) {
                            while (JSONObject(native.request("media.snapshot", target(before.mediaId, before.generation))).getString("phase") != "closed") delay(50)
                        }
                    }.onFailure { diagnostics.record("remote.media.cleanup_error session=$serial stage=media_stop code=${it.diagnosticFailure()}", durable = true) }
                }
                authorization?.let { authId ->
                    runCatching { bindings.release(authId) }
                        .onFailure { diagnostics.record("remote.media.cleanup_error session=$serial stage=bindings_release code=${it.diagnosticFailure()}", durable = true) }
                }
                capture?.let { bridge ->
                    runCatching { bridge.stopAndJoin() }
                        .onFailure { diagnostics.record("remote.media.cleanup_error session=$serial stage=capture_join code=${it.diagnosticFailure()}", durable = true) }
                }
                if (before.captureId != 0L) runCatching { objects.remove(before.captureId) }
                synchronized(surfaceMonitor) {
                    // 覆盖 stop 与 registerSurfaceFor 并发时，停止信号之后才完成的登记。
                    playbackVolume.clear()
                    audioSurface?.let(NativeBridge::unbindStreamAudio); audioSurface = null
                    if (surface != 0L) {
                        runCatching { objects.remove(surface) }
                        surface = 0
                    }
                }
            } finally {
                authorization = null; capture = null; streamAttempt = null
                if (foreground) { sessions().releaseMedia(); foreground = false }
                runCatching { lease?.close() }; lease = null
                diagnostics.record("remote.media.closed session=$serial frames=${before.presented}", durable = true)
                mutable.update { it.copy(phase = "closed", authorization = null, mediaId = 0, generation = 0, captureId = 0, invitation = "",
                    detail = "已停止；重试请重新确认身份并授权") }
            }
        } }
    }
    internal fun authorizationForVerification(): ULong? = authorization
    internal fun captureForVerification(): HostCaptureBridge? = capture
    internal fun accessibilityForVerification() = io.github.chenming0v0.oreach.android.media.host.RemoteAccessibilityService.current
    private fun fail(error: Throwable) = fail(error, streamAttempt)
    private fun fail(error: Throwable, attempt: StreamStartAttempt?) {
        if (state.value.authorization != null) {
            diagnostics.record("remote.media.failed session=$sessionSerial code=${error.diagnosticFailure()} exception=${error.javaClass.simpleName}", durable = true)
        }
        attempt?.let { streamConfiguration.owner.failed(it.key, error.message?.take(512) ?: "媒体操作失败") }
        accepted.completeExceptionally(error)
        mutable.update { it.copy(failure = error.message?.take(512) ?: "媒体操作失败", phase = if (it.active) it.phase else "failed") }
    }
}
