// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.service

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.android.NativeEnginePort
import io.github.chenming0v0.oreach.android.permissions.SessionPermissions
import io.github.chenming0v0.oreach.android.permissions.requiresLocalNetwork
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class SessionController(private val context: Context, private val native: NativeEnginePort) : EnginePort {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val actions = Mutex()
    private val epoch = AtomicLong()
    private val notices = MutableStateFlow<String?>(null)
    val notice = notices.asStateFlow()
    @Volatile private var serviceToken: Long? = null
    @Volatile private var ready: CompletableDeferred<Unit>? = null
    private var nextToken = 0L

    init {
        scope.launch {
            while (true) {
                delay(2000)
                actions.withLock {
                    if (serviceToken != null) {
                        try {
                            val status = Json.parseToJsonElement(native.request("status", "{}")).jsonObject
                            if (status["status"]?.jsonPrimitive?.content !in setOf("listening", "connecting", "connected")) {
                                val error = status["error"]
                                notices.value = when (error) {
                                    is JsonObject -> error["message"]?.jsonPrimitive?.content
                                    is JsonPrimitive -> error.content
                                    else -> null
                                }?.take(512)
                                finishLocked()
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            notices.value = "控制通道状态读取失败，会话已停止，请重新连接。"
                            finishLocked()
                        }
                    }
                }
            }
        }
    }

    override suspend fun request(operation: String, payload: String): String {
        require(operation != "export_identity") { "unsupported: 身份导出仅供平台安全存储使用" }
        val ticket = if (operation == "disconnect") epoch.incrementAndGet() else epoch.get()
        // 页面只等待结果；建立和显式断开由 Application 持有，重建页面不取消会话。
        return if (operation in setOf("listen", "connect", "disconnect")) {
            scope.async { performRequest(operation, payload, ticket) }.await()
        } else {
            performRequest(operation, payload, ticket)
        }
    }

    private suspend fun performRequest(operation: String, payload: String, ticket: Long): String =
        withContext(Dispatchers.IO) {
            actions.withLock {
                check(ticket == epoch.get()) { "unavailable: 连接操作已取消" }
                val opens = operation in setOf("listen", "connect")
                if (requiresLocalNetwork(operation, payload)) checkNetworkPermission()
                try {
                    if (opens) {
                        notices.value = null
                        ensureForeground()
                    }
                    val result = native.request(operation, payload)
                    currentCoroutineContext().ensureActive()
                    check(!opens || ticket == epoch.get()) { "unavailable: 连接已由停止操作取消" }
                    if (operation == "disconnect") finishLocked()
                    result
                } catch (failure: Exception) {
                    if (opens && ticket == epoch.get()) notices.value = "控制通道建立失败，请重新连接。"
                    if (opens || operation == "disconnect") withContext(NonCancellable) { finishLocked() }
                    throw failure
                }
            }
        }

    private fun checkNetworkPermission() {
        if (Build.VERSION.SDK_INT >= 37 && ContextCompat.checkSelfPermission(
                context, SessionPermissions.LOCAL_NETWORK,
            ) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("unavailable: 未获得局域网权限，无法访问设备网络")
        }
    }

    private suspend fun ensureForeground() {
        if (serviceToken != null) return
        val signal = CompletableDeferred<Unit>()
        val token = ++nextToken
        ready = signal
        serviceToken = token
        withContext(Dispatchers.Main.immediate) {
            ContextCompat.startForegroundService(context, Intent(context, SessionService::class.java)
                .putExtra(SessionService.EXTRA_TOKEN, token))
        }
        check(withTimeoutOrNull(5000) { signal.await(); true } == true) {
            "unavailable: 前台服务启动超时，请返回应用后重试"
        }
    }

    fun foregroundReady(token: Long) {
        if (serviceToken == token) ready?.complete(Unit)
    }

    fun foregroundFailed(token: Long) {
        if (serviceToken == token) ready?.completeExceptionally(
            IllegalStateException("unavailable: 无法启动设备会话前台服务，请返回应用后重试"),
        )
    }

    fun serviceDestroyed(token: Long) {
        if (serviceToken == token) {
            foregroundFailed(token)
            stop()
        }
    }

    fun stop() {
        epoch.incrementAndGet()
        scope.launch { actions.withLock { finishLocked() } }
    }

    private suspend fun finishLocked() {
        // 先使服务回调失效，防止正常停止递归触发清理。
        serviceToken = null
        ready = null
        try {
            native.close()
        } catch (_: Exception) {
            notices.value = "控制通道清理失败，请重新启动应用。"
        } finally {
            withContext(Dispatchers.Main.immediate) { context.stopService(Intent(context, SessionService::class.java)) }
        }
    }

    override fun shutdown() = stop()
}
