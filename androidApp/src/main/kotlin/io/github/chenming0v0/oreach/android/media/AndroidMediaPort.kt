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
    private class Owner(val auth: MediaAuthorization) {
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
    private val mutable = MutableStateFlow(MediaPlatformState(clientReason = "正在加载Android媒体组件", hostReason = "正在加载Android媒体组件"))
    override val state = mutable.asStateFlow()
    init {
        coordinator.scope.launch {
            try {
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
                    mutable.update { it.copy(permissionHint = value.failure ?: value.detail.takeIf { value.active },
                        inputAvailable = !value.host && (input.absoluteMouse || input.relativeMouse || input.text || input.touch),
                        inputEnabled = coordinator.inputEnabled && value.phase == "streaming",
                        volumeAvailable = volume != null, volume = volume ?: 100) }
                }
            }
        }
    }
    override suspend fun start(authorization: MediaAuthorization): String {
        val held = synchronized(monitor) {
            check(configured) { "unsupported: Android媒体组件不可用" }
            check(owner == null) { "busy: 上次媒体资源尚未回收" }
            check(interrupted != authorization) { "cancelled: 本次批准已被取消" }
            Owner(authorization).also { value ->
                owner = value; revision++
                mutable.update { it.copy(clientAvailable = false, hostAvailable = false,
                    clientReason = "当前媒体会话仍持有资源", hostReason = "当前媒体会话仍持有资源",
                    volumeAvailable = false, volume = 100) }
                value.starting = coordinator.scope.async { coordinator.begin(authorization) { value.cancelled.get() } }
            }
        }
        return held.starting.await()
    }
    override suspend fun interrupt(authorization: MediaAuthorization) {
        val held = synchronized(monitor) {
            if (owner != null && owner?.auth != authorization) return
            interrupted = authorization
            owner?.also {
                it.cancelled.set(true)
                mutable.update { state -> state.copy(volumeAvailable = false, volume = 100) }
            }
        }
        if (held != null) coordinator.stop()
    }
    override suspend fun release(authorization: MediaAuthorization) = withContext(Dispatchers.IO + NonCancellable) {
        interrupt(authorization)
        val held = synchronized(monitor) { owner?.takeIf { it.auth == authorization } } ?: return@withContext
        releaseGate.withLock {
            if (synchronized(monitor) { owner !== held }) return@withLock
            withTimeout(20_000) { held.starting.join() }
            coordinator.stopAndAwait()
            withContext(Dispatchers.Main.immediate) { window?.get()?.let { applyFullscreen(it, false) } }
            synchronized(monitor) { if (owner === held) {
                owner = null; revision++
                mutable.update { it.copy(clientAvailable = configured, hostAvailable = configured, clientReason = "", hostReason = "",
                    fullscreen = false, volumeAvailable = false, volume = 100) }
            } }
        }
    }
    override fun onUiDetached(authorization: MediaAuthorization?) {
        val captured = synchronized(monitor) { (authorization ?: owner?.auth) to revision }
        val current = captured.first
        // 离屏时立即捕获所有者；即使当时auth为空，迟到任务也不能关闭后来建立的会话。
        coordinator.scope.launch {
            runCatching {
                if (synchronized(monitor) { revision != captured.second || (current != null && owner?.auth?.let { it != current } == true) }) return@runCatching
                if (current != null) interrupt(current)
                native.request("disconnect", "{}")
                if (current != null) release(current)
            }.onFailure { failure -> mutable.update { it.copy(permissionHint = "回收未完成，请重试停止：${failure.message}") } }
        }
    }
    fun attachWindow(activity: ComponentActivity) {
        val attached = activity.window
        window = java.lang.ref.WeakReference(attached)
        mutable.update { it.copy(fullscreenAvailable = true) }
        applyFullscreen(attached, mutable.value.fullscreen)
    }
    fun detachWindow(activity: ComponentActivity) {
        val attached = window?.get()
        if (attached !== activity.window) return
        window = null
        applyFullscreen(activity.window, false)
        mutable.update { it.copy(fullscreenAvailable = false, fullscreen = false) }
    }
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
    override suspend fun setInputEnabled(target: MediaTarget, enabled: Boolean) {
        checkTarget(target); coordinator.enableInput(enabled)
        mutable.update { it.copy(inputEnabled = enabled) }
    }
    private fun currentVolume(): Int? = owner?.takeUnless { it.cancelled.get() }?.let { held ->
        runCatching { coordinator.playbackVolume.percent(held.auth) }.getOrNull()
    }
    override suspend fun setVolume(target: MediaTarget, percent: Int) = withContext(Dispatchers.IO) {
        synchronized(monitor) {
            val held = owner?.takeUnless { it.cancelled.get() } ?: error("cancelled: 本次批准已停止")
            val applied = coordinator.playbackVolume.setVolume(held.auth, target, percent)
            check(currentVolume() == applied) { "cancelled: 调整音量时音频已停止" }
            mutable.update { it.copy(volumeAvailable = true, volume = applied) }
        }
    }
    override suspend fun setFullscreen(target: MediaTarget, enabled: Boolean) = withContext(Dispatchers.Main.immediate) {
        checkTarget(target)
        val attached = window?.get() ?: error("unsupported: Activity窗口当前不可用")
        applyFullscreen(attached, enabled)
        mutable.update { it.copy(fullscreen = enabled) }
    }
}
