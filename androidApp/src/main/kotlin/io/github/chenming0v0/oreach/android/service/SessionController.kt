// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.service

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.android.NativeEnginePort
import io.github.chenming0v0.oreach.android.diagnostics.AndroidDiagnostics
import io.github.chenming0v0.oreach.android.permissions.SessionPermissions
import io.github.chenming0v0.oreach.android.permissions.requiresLocalNetwork
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

class SessionController(
    private val context: Context,
    private val native: NativeEnginePort,
    private val diagnostics: AndroidDiagnostics? = null,
    private val stopMedia: suspend () -> Unit = {},
) : EnginePort {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val serviceLock = Mutex()
    private val epoch = AtomicLong()
    private val notices = MutableStateFlow<String?>(null)
    val notice = notices.asStateFlow()
    @Volatile private var serviceToken: Long? = null
    @Volatile private var ready: CompletableDeferred<Unit>? = null
    private var nextToken = 0L
    private var mediaHolds = 0
    private var opening = 0

    init {
        scope.launch {
            while (true) {
                delay(2000)
                val token = serviceToken ?: continue
                val revision = epoch.get()
                try {
                    val status = JSONObject(native.request("status", "{}"))
                    serviceLock.withLock {
                        if (token == serviceToken && revision == epoch.get() && opening == 0 && mediaHolds == 0 &&
                            status.optString("status") !in setOf("listening", "connecting", "connected")) finishLocked()
                    }
                } catch (_: Exception) { notices.value = "控制通道状态读取失败，请重试或停止会话。" }
            }
        }
    }

    override suspend fun request(operation: String, payload: String): String {
        require(operation != "export_identity") { "unsupported: 身份导出仅供平台安全存储使用" }
        val ticket = if (operation in setOf("disconnect", "listen", "connect")) epoch.incrementAndGet() else epoch.get()
        return if (operation in setOf("listen", "connect", "disconnect")) {
            scope.async { perform(operation, payload, ticket) }.await()
        } else perform(operation, payload, ticket)
    }

    private suspend fun perform(operation: String, payload: String, ticket: Long): String = withContext(Dispatchers.IO) {
        val opens = operation in setOf("listen", "connect")
        if (requiresLocalNetwork(operation, payload)) checkNetworkPermission()
        if (opens) serviceLock.withLock {
            check(ticket == epoch.get()) { "cancelled: 连接已取消" }
            check(opening == 0) { "busy: 上一次连接仍在结束，请稍后重试" }
            opening++
            try { ensureForeground() } catch (failure: Exception) { opening--; finishLocked(); throw failure }
        }
        try {
            // 请求完全在服务锁外；status/disconnect/logout 可以立即进入原生引擎。
            check(!opens || ticket == epoch.get()) { "cancelled: 连接已取消" }
            val result = native.request(operation, payload)
            if (opens && ticket != epoch.get()) {
                native.request("disconnect", "{}")
                error("cancelled: 连接已由停止操作取消")
            }
            if (operation == "disconnect") {
                drainOpening(ticket)
                serviceLock.withLock { if (mediaHolds == 0 && ticket == epoch.get()) finishLocked() }
            }
            result
        } catch (failure: Exception) {
            if (opens) {
                if (ticket == epoch.get()) notices.value = "控制通道建立失败，请重新连接。"
                withContext(NonCancellable) { serviceLock.withLock { if (mediaHolds == 0 && opening <= 1) finishLocked() } }
            }
            throw failure
        } finally { if (opens) serviceLock.withLock { opening-- } }
    }

    suspend fun holdMedia() = serviceLock.withLock {
        checkNetworkPermission()
        try { ensureForeground() } catch (failure: Exception) { finishLocked(); throw failure }
        mediaHolds++
    }
    suspend fun releaseMedia() = serviceLock.withLock {
        check(mediaHolds > 0)
        mediaHolds--
        // 诊断连接可与媒体入口共存；由状态轮询决定何时移除服务。
    }

    private fun checkNetworkPermission() {
        if (Build.VERSION.SDK_INT >= 37 && ContextCompat.checkSelfPermission(context, SessionPermissions.LOCAL_NETWORK)
            != PackageManager.PERMISSION_GRANTED) throw SecurityException("permission_denied: 未获得局域网权限")
    }
    private suspend fun ensureForeground() {
        if (serviceToken != null) return
        val signal = CompletableDeferred<Unit>()
        val token = ++nextToken
        ready = signal; serviceToken = token
        withContext(Dispatchers.Main.immediate) {
            ContextCompat.startForegroundService(context, Intent(context, SessionService::class.java)
                .putExtra(SessionService.EXTRA_TOKEN, token))
        }
        check(withTimeoutOrNull(5000) { signal.await(); true } == true) { "unavailable: 前台服务启动超时" }
    }
    fun foregroundReady(token: Long) { if (serviceToken == token) ready?.complete(Unit) }
    fun foregroundFailed(token: Long) {
        if (serviceToken == token) ready?.completeExceptionally(IllegalStateException("unavailable: 前台服务启动失败"))
    }
    fun serviceDestroyed(token: Long) {
        if (serviceToken == token) {
            diagnostics?.record("remote.service.destroyed", durable = true)
            foregroundFailed(token)
            stop()
        }
    }
    fun stop() {
        val ticket = epoch.incrementAndGet()
        scope.launch {
            try {
                // 两种停止独立发出；媒体 join 不应延迟控制通道的取消。
                coroutineScope {
                    val disconnect = async { native.request("disconnect", "{}"); drainOpening(ticket) }
                    stopMedia()
                    disconnect.await()
                }
                serviceLock.withLock { if (ticket == epoch.get()) finishLocked() }
            } catch (_: Exception) { notices.value = "会话资源尚未回收，请再次点击停止。" }
        }
    }
    private suspend fun drainOpening(ticket: Long) {
        withTimeout(15_000) {
            while (serviceLock.withLock { opening != 0 } && ticket == epoch.get()) {
                native.request("disconnect", "{}")
                delay(25)
            }
        }
    }
    private suspend fun finishLocked() {
        serviceToken = null; ready = null
        withContext(Dispatchers.Main.immediate) { context.stopService(Intent(context, SessionService::class.java)) }
    }
    override fun shutdown() = stop()
}
