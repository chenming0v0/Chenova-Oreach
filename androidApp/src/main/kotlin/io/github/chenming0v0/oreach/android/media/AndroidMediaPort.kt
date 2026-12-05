// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import android.view.Window
import androidx.activity.ComponentActivity
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.github.chenming0v0.oreach.android.NativeEnginePort
import io.github.chenming0v0.oreach.domain.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.withLock

/** 独立于Compose任务的应用级所有者；interrupt不取得start/release的等待锁。 */
class AndroidMediaPort(private val native: NativeEnginePort, val coordinator: MediaCoordinator, private val bindings: MediaBindings) : MediaPlatformPort {
    private class Owner(val auth: MediaAuthorization, val attempt: StreamStartAttempt?) {
        val cancelled = AtomicBoolean()
        lateinit var starting: Deferred<String>
    }
    private val monitor = Any()
    private var owner: Owner? = null
    private var revision = 0L
    private var interrupted: MediaAuthorization? = null
    @Volatile private var configured = false
    private val releaseGate = kotlinx.coroutines.sync.Mutex()
    @Volatile private var window: java.lang.ref.WeakReference<Window>? = null
    private var remoteSessionWindow: java.lang.ref.WeakReference<Window>? = null
    private val mutable = MutableStateFlow(MediaPlatformState(clientReason = "正在加载Android媒体组件", hostReason = "正在加载Android媒体组件"))
    override val state = mutable.asStateFlow()
    override val streamConfigurationPort: StreamConfigurationPort = coordinator.currentStreamConfiguration.controller
    private var requestedInputEnabled = true
    @Volatile private var pipInput: Pair<PipSession, Boolean>? = null
    private val verifiedPip = MutableStateFlow<PipSession?>(null)
    internal val pipAuthorization = verifiedPip.asStateFlow()
    internal val pipSurface = AndroidPipSurface()
    internal val pip = AndroidPipOwner(coordinator.scope, pipSurface,
        current = { pipSession()?.takeIf { it == verifiedPip.value } },
        authorized = ::pipAuthorized, inputGate = ::pipInputGate,
        flushInput = ::reconcilePipInput, closeSession = ::closePipSession)
    init {
        coordinator.scope.launch(Dispatchers.Main.immediate) { verifiedPip.collect { pip.refresh() } }
        coordinator.scope.launch {
            try {
                coordinator.streamConfiguration.owner.restorePreferences()
                bindings.configure(); configured = true
                mutable.update { it.copy(clientAvailable = true, hostAvailable = true, clientReason = "", hostReason = "") }
            } catch (failure: Exception) { mutable.update { it.copy(clientReason = failure.message.orEmpty(), hostReason = failure.message.orEmpty()) } }
        }
        coordinator.scope.launch {
            combine(coordinator.state, coordinator.playbackVolume.changes) { _, _ -> Unit }.collect {
                synchronized(monitor) {
                    val value = coordinator.state.value
                    val input = value.input
                    val volume = currentVolume()
                    val session = pipSession()
                    verifiedPip.value = session?.takeIf(::pipAuthorized)
                    mutable.update { it.copy(permissionHint = value.failure ?: value.detail.takeIf { value.active },
                        inputAvailable = !value.host && (input.absoluteMouse || input.relativeMouse || input.rawKeyboard || input.text || input.touch),
                        inputEnabled = coordinator.inputEnabled && value.phase == "streaming" && pipInput?.second != true,
                        volumeAvailable = volume != null, volume = volume ?: 100) }
                }
            }
        }
    }
    override suspend fun start(authorization: MediaAuthorization): String {
        val held = synchronized(monitor) {
            check(configured) { "unsupported: Android媒体组件不可用" }
            check(owner == null) { "busy: 上次媒体资源尚未回收" }
            check(interrupted != authorization) { "cancelled: 远控会话已取消" }
            val attempt = if (authorization.role == MediaRole.Client) coordinator.streamConfiguration.owner.begin(authorization) else null
            Owner(authorization, attempt).also { value ->
                owner = value; revision++
                requestedInputEnabled = true; pipInput = null; verifiedPip.value = null
                mutable.update { it.copy(clientAvailable = false, hostAvailable = false,
                    clientReason = "当前媒体会话仍持有资源", hostReason = "当前媒体会话仍持有资源",
                    volumeAvailable = false, volume = 100) }
                value.starting = coordinator.scope.async {
                    try { coordinator.begin(authorization, attempt) { value.cancelled.get() } }
                    catch (failure: Exception) {
                        attempt?.let { coordinator.streamConfiguration.owner.failed(it.key, failure.message ?: "媒体启动失败") }
                        throw failure
                    }
                }
            }
        }
        return held.starting.await()
    }
    override suspend fun interrupt(authorization: MediaAuthorization) = interrupt(authorization, "platform_interrupt")

    private fun interrupt(authorization: MediaAuthorization, reason: String) {
        synchronized(monitor) {
            if (owner != null && owner?.auth != authorization) return
            interrupted = authorization
            owner?.also {
                it.cancelled.set(true)
                verifiedPip.value = null
                mutable.update { state -> state.copy(volumeAvailable = false, volume = 100) }
                coordinator.stop(reason)
            }
        }
    }
    override suspend fun release(authorization: MediaAuthorization) = withContext(Dispatchers.IO + NonCancellable) {
        interrupt(authorization)
        val held = synchronized(monitor) { owner?.takeIf { it.auth == authorization } } ?: return@withContext
        releaseGate.withLock {
            if (synchronized(monitor) { owner !== held }) return@withLock
            releaseOwner(held)
        }
    }
    private suspend fun releaseOwner(held: Owner) {
        withTimeout(20_000) { held.starting.join() }
        coordinator.stopAndAwait()
        synchronized(monitor) { if (owner === held) {
            held.attempt?.let { coordinator.streamConfiguration.owner.closed(it.key) }
            owner = null; revision++
            pipInput = null; verifiedPip.value = null
            mutable.update { it.copy(clientAvailable = configured, hostAvailable = configured, clientReason = "", hostReason = "",
                inputEnabled = false, fullscreen = false, volumeAvailable = false, volume = 100) }
        } }
        withContext(Dispatchers.Main.immediate) { window?.get()?.let { applySessionSystemBars(it) } }
    }
    override fun onUiDetached(authorization: MediaAuthorization?) {
        val captured = synchronized(monitor) { (authorization ?: owner?.auth) to revision }
        val current = captured.first
        // 控制面监听/握手由 Application 的 SessionController 持有，Activity 重建或离屏不得断开；
        // 只有本 UI 实际持有的媒体会话才在这里回收。
        if (current == null) return
        // 离屏时立即捕获所有者；即使当时auth为空，迟到任务也不能关闭后来建立的会话。
        coordinator.scope.launch {
            runCatching {
                releaseGate.withLock {
                    val held = synchronized(monitor) {
                        if (revision != captured.second || (current != null && owner?.auth?.let { it != current } == true)) return@withLock
                        owner
                    }
                    if (current != null) interrupt(current, "ui_detached")
                    native.request("disconnect", "{}")
                    if (held != null) releaseOwner(held)
                }
            }.onFailure { failure -> mutable.update { it.copy(permissionHint = "回收未完成，请重试停止：${failure.message}") } }
        }
    }
    fun attachWindow(activity: ComponentActivity) {
        val attached = activity.window
        window = java.lang.ref.WeakReference(attached)
        mutable.update { it.copy(fullscreenAvailable = true) }
        applySessionSystemBars(attached)
    }
    internal fun setRemoteSessionVisible(activity: ComponentActivity, visible: Boolean) {
        val target = activity.window
        if (visible) remoteSessionWindow = java.lang.ref.WeakReference(target)
        else if (remoteSessionWindow?.get() === target) remoteSessionWindow = null
        if (window?.get() === target) applySessionSystemBars(target)
    }
    fun detachWindow(activity: ComponentActivity) {
        val attached = window?.get()
        if (attached !== activity.window) return
        window = null
        applyFullscreen(activity.window, false)
        mutable.update { it.copy(fullscreenAvailable = false, fullscreen = false) }
    }
    private fun applySessionSystemBars(target: Window, fullscreen: Boolean = mutable.value.fullscreen) =
        applyFullscreen(target, fullscreen || remoteSessionWindow?.get() === target)

    private fun applyFullscreen(target: Window, enabled: Boolean) {
        val controller = WindowInsetsControllerCompat(target, target.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (enabled) controller.hide(WindowInsetsCompat.Type.systemBars())
        else controller.show(WindowInsetsCompat.Type.systemBars())
    }
    private fun checkTarget(target: MediaTarget) {
        val current = coordinator.state.value
        check(current.mediaId.toULong() == target.mediaId && current.generation.toULong() == target.generation && current.phase == "streaming") { "stale_generation: 媒体目标已变化" }
    }
    override suspend fun setInputEnabled(target: MediaTarget, enabled: Boolean) = releaseGate.withLock {
        checkTarget(target)
        synchronized(monitor) { requestedInputEnabled = enabled }
        val applied = enabled && pipInput?.second != true
        coordinator.enableInput(applied)
        mutable.update { it.copy(inputEnabled = applied) }
    }

    private fun pipSession(): PipSession? = synchronized(monitor) {
        val held = owner?.takeUnless { it.cancelled.get() } ?: return@synchronized null
        val local = coordinator.state.value
        val target = MediaTarget(local.mediaId.toULong(), local.generation.toULong())
        val changing = coordinator.currentStreamConfiguration.retainsPresentation(target)
        if (held.auth.role != MediaRole.Client || local.host || local.authorization != held.auth ||
            (local.phase != "streaming" && !changing) || local.phase in setOf("stopping", "closed", "failed") ||
            local.presented <= 0 || local.failure != null || local.mediaId == 0L) return@synchronized null
        PipSession(held.auth, target)
    }
    private fun pipAuthorized(session: PipSession): Boolean = runCatching {
        val id = coordinator.authorizationForVerification() ?: return@runCatching false
        if (pipSession() != session) return@runCatching false
        if (!coordinator.currentStreamConfiguration.retainsPresentation(session.target))
            return@runCatching bindings.clientPlaybackAuthorized(id, session.authorization, session.target)
        // 切换期间仍核真实批准和可信offer；不因暂时等待新帧结束既有PiP窗口。
        val view = bindings.status(id)
        val offer = org.json.JSONObject(bindings.offer())
        view.phase == io.github.chenming0v0.oreach.ffi.MediaAuthorizationPhase.READY &&
            view.role == io.github.chenming0v0.oreach.ffi.PlatformMediaRole.CLIENT &&
            view.sessionId == session.authorization.sessionId && view.generation == session.authorization.generation &&
            view.peerDeviceId == session.authorization.peerDeviceId &&
            offer.getString("session_id") == session.authorization.sessionId &&
            offer.getString("generation").toULong() == session.authorization.generation
    }.getOrDefault(false)

    private fun pipInputGate(session: PipSession, blocked: Boolean) {
        synchronized(monitor) {
            if (pipSession() != session || pipInput == (session to blocked)) return
            pipInput = session to blocked
            coordinator.setPipInputBlocked(blocked)
            if (blocked) mutable.update { it.copy(inputEnabled = false) }
        }
        coordinator.scope.launch {
            runCatching { reconcilePipInput(session) }.onFailure { closePipSession(session) }
        }
    }
    private suspend fun reconcilePipInput(session: PipSession) = withContext(Dispatchers.IO) {
        releaseGate.withLock {
            if (pipSession() != session) return@withLock
            val enabled = synchronized(monitor) { requestedInputEnabled && pipInput?.second != true }
            if (enabled && !pipAuthorized(session)) return@withLock
            if (!enabled || coordinator.inputEnabled != enabled) coordinator.enableInput(enabled)
            if (pipSession() == session) mutable.update { it.copy(inputEnabled = enabled && pipInput?.second != true) }
        }
    }
    private fun closePipSession(session: PipSession) {
        val held = synchronized(monitor) {
            val value = owner?.takeIf { it.auth == session.authorization } ?: return
            val local = coordinator.state.value
            if (local.authorization != session.authorization || local.mediaId.toULong() != session.target.mediaId ||
                local.generation.toULong() != session.target.generation) return
            value.cancelled.set(true); interrupted = session.authorization; verifiedPip.value = null
            mutable.update { it.copy(inputEnabled = false) }
            // 持有 owner 身份锁时同步退休；不能等 releaseGate，也不能误停后来接管的会话。
            coordinator.stop("pip_closed")
            value
        }
        coordinator.scope.launch {
            runCatching {
                releaseGate.withLock {
                    if (synchronized(monitor) { owner !== held }) return@withLock
                    // 锁内先断开再释放 owner；新会话不能插入旧 disconnect 之前。
                    native.request("disconnect", "{}")
                    releaseOwner(held)
                }
            }.onFailure { failure -> mutable.update { it.copy(permissionHint = "回收画中画未完成：${failure.message}") } }
        }
    }
    private fun currentVolume(): Int? = owner?.takeUnless { it.cancelled.get() }?.let { held ->
        runCatching { coordinator.playbackVolume.percent(held.auth) }.getOrNull()
    }
    override suspend fun setVolume(target: MediaTarget, percent: Int) = withContext(Dispatchers.IO) {
        synchronized(monitor) {
            val held = owner?.takeUnless { it.cancelled.get() } ?: error("cancelled: 远控会话已停止")
            val applied = coordinator.playbackVolume.setVolume(held.auth, target, percent)
            check(currentVolume() == applied) { "cancelled: 调整音量时音频已停止" }
            mutable.update { it.copy(volumeAvailable = true, volume = applied) }
        }
    }
    override suspend fun setFullscreen(target: MediaTarget, enabled: Boolean) = withContext(Dispatchers.Main.immediate) {
        checkTarget(target)
        val attached = window?.get() ?: error("unsupported: Activity窗口当前不可用")
        applySessionSystemBars(attached, enabled)
        mutable.update { it.copy(fullscreen = enabled) }
    }
}
