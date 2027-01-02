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

private const val STATUS_FAILURE = "控制通道状态读取失败，请重试或停止会话。"
private const val STOP_FAILURE = "会话资源尚未回收，请再次点击停止。"

// 媒体授权已到达时，MediaCoordinator 可能还没来得及接管前台服务。
private val ACTIVE_CONTROL_STATES = setOf(
    "listening", "connecting", "handshaking", "awaiting_approval", "connected", "media_authorized", "transport_ready",
)

class SessionController(
    private val context: Context,
    private val native: NativeEnginePort,
    private val diagnostics: AndroidDiagnostics? = null,
    private val stopMedia: suspend () -> Unit = {},
) : EnginePort {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val serviceLock = Mutex()
    private val stopLock = Mutex()
    private val epoch = AtomicLong()
    private val notices = MutableStateFlow<String?>(null)
    val notice = notices.asStateFlow()
    @Volatile private var serviceToken: Long? = null
    @Volatile private var ready: CompletableDeferred<Unit>? = null
    private var nextToken = 0L
    private var mediaHolds = 0
    private var backgroundListening = false
    private var stopping = false
    private var opening = 0

    fun consumeNotice(message: String): Boolean = notices.compareAndSet(message, null)

    init {
        scope.launch {
            var failedToken: Long? = null
            while (true) {
                delay(2000)
                val token = serviceToken ?: continue
                val revision = epoch.get()
                try {
                    // 过期的轮询不能重建已回收的引擎，或停止新一轮会话。
                    val active = native.callIfOpen {
                        JSONObject(it.request("status", "{}")).getString("status") in ACTIVE_CONTROL_STATES
                    } == true
                    serviceLock.withLock {
                        if (token != serviceToken || revision != epoch.get() || stopping) return@withLock
                        failedToken = null
                        consumeNotice(STATUS_FAILURE)
                        if (!active && opening == 0 && mediaHolds == 0) finishLocked()
                    }
                } catch (cancelled: CancellationException) { throw cancelled
                } catch (_: Exception) {
                    serviceLock.withLock {
                        if (token == serviceToken && revision == epoch.get() && !stopping && failedToken != token) {
                            failedToken = token
                            notices.compareAndSet(null, STATUS_FAILURE)
                        }
                    }
                }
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
        if (Build.VERSION.SDK_INT >= 37 && requiresLocalNetwork(operation, payload)) checkNetworkPermission()
        if (opens) serviceLock.withLock {
            check(ticket == epoch.get()) { "cancelled: 连接已取消" }
            check(opening == 0 && !stopping) { "busy: 上一次连接仍在结束，请稍后重试" }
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
                // 连接错误由 ConnectionStore 按原始错误码展示，服务只负责回收。
                withContext(NonCancellable) { serviceLock.withLock { if (mediaHolds == 0 && opening <= 1) finishLocked() } }
            }
            throw failure
        } finally { if (opens) serviceLock.withLock { opening-- } }
    }

    suspend fun setBackgroundListening(enabled: Boolean) = serviceLock.withLock {
        if (enabled) check(!stopping) { "busy: 上一次连接仍在结束，请稍后开启后台接收" }
        backgroundListening = enabled
        if (enabled) {
            try { checkNetworkPermission(); ensureForeground() }
            catch (failure: Exception) {
                backgroundListening = false
                withContext(NonCancellable) { finishLocked() }
                throw failure
            }
        }
        if (serviceToken != null) withContext(Dispatchers.Main.immediate) {
            SessionService.updateNotification(context, backgroundListening)
        }
    }

    suspend fun holdMedia() = serviceLock.withLock {
        check(!stopping) { "busy: 上一次连接仍在结束，请稍后重试" }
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
        val signal = withContext(Dispatchers.Main.immediate) {
            if (serviceToken != null) return@withContext requireNotNull(ready)
            val next = CompletableDeferred<Unit>()
            val token = ++nextToken
            ready = next; serviceToken = token
            ContextCompat.startForegroundService(context, Intent(context, SessionService::class.java)
                .putExtra(SessionService.EXTRA_TOKEN, token))
            next
        }
        check(withTimeoutOrNull(5000) { signal.await(); true } == true) { "unavailable: 前台服务启动超时" }
    }
    fun ownsService(token: Long) = token >= 0 && serviceToken == token
    fun adoptService(): Long {
        serviceToken?.let { return it }
        val token = ++nextToken
        serviceToken = token
        ready = CompletableDeferred(Unit)
        return token
    }
    fun foregroundReady(token: Long) { if (serviceToken == token) ready?.complete(Unit) }
    fun foregroundFailed(token: Long) {
        if (serviceToken == token) ready?.completeExceptionally(IllegalStateException("unavailable: 前台服务启动失败"))
    }
    fun serviceDestroyed(token: Long) {
        if (serviceToken == token) {
            diagnostics?.record("remote.service.destroyed", durable = true)
            foregroundFailed(token)
            serviceToken = null; ready = null
            consumeNotice(STATUS_FAILURE)
        }
    }
    fun stop() {
        scope.launch { runCatching { stopAndAwait() } }
    }

    suspend fun stopAndAwait(releaseMediaOwner: suspend () -> Unit = stopMedia): Unit = stopLock.withLock {
        val ticket = epoch.incrementAndGet()
        serviceLock.withLock { backgroundListening = false; stopping = true }
        try {
            // 控制取消与媒体回收并发；等已提交的自动接入退出后再最终关闭 Tailscale 监听。
            val results = supervisorScope {
                listOf(
                    async { runCatching { native.request("disconnect", "{}"); drainOpening(ticket) } },
                    async { runCatching { releaseMediaOwner() } },
                ).awaitAll()
            }
            val tailnet = runCatching { native.request("tailnet_media", """{"op":"stop"}""") }
            (results + tailnet).firstOrNull { it.isFailure }?.getOrThrow()
            serviceLock.withLock { finishLocked() }
            consumeNotice(STOP_FAILURE)
        } catch (failure: Exception) {
            notices.value = STOP_FAILURE
            throw failure
        } finally { withContext(NonCancellable) { serviceLock.withLock { stopping = false } } }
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
        if (backgroundListening) return
        withContext(Dispatchers.Main.immediate) {
            serviceToken = null; ready = null
            consumeNotice(STATUS_FAILURE)
            context.stopService(Intent(context, SessionService::class.java))
        }
    }
    override fun shutdown() = stop()
}
