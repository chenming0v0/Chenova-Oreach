// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.SecretStore
import io.github.chenming0v0.oreach.android.diagnostics.AndroidDiagnostics
import io.github.chenming0v0.oreach.android.diagnostics.RemoteConnectionLog
import io.github.chenming0v0.oreach.ffi.Engine
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.util.concurrent.atomic.AtomicBoolean

/** 应用持有唯一实例；调用和平台登记各持租约，关闭失败保留同一 Engine 供重试。 */
class NativeEnginePort(
    private val secrets: SecretStore,
    private val configure: (Engine) -> Unit = {},
    private val beforeLoad: () -> Unit = {},
    private val diagnostics: AndroidDiagnostics? = null,
) : EnginePort {
    private val remoteLog = diagnostics?.let { RemoteConnectionLog(it::record) }
    private val monitor = Any()
    private val closeQueue = Mutex()
    private val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var engine: Engine? = null
    private var closing = false
    private var calls = 0
    private var resources = 0

    class Lease internal constructor(val engine: Engine, private val release: () -> Unit) : AutoCloseable {
        private val released = AtomicBoolean()
        override fun close() { if (released.compareAndSet(false, true)) release() }
    }

    /** 登记 Surface、Projection 或授权作业前获取，完成注销和 join 后才释放。 */
    fun retain(): Lease = synchronized(monitor) {
        check(!closing) { "busy: 引擎正在关闭，请重试清理" }
        val current = instanceLocked()
        resources++
        Lease(current) { synchronized(monitor) { resources-- } }
    }

    fun <T> call(block: (Engine) -> T): T {
        val current = synchronized(monitor) {
            check(!closing) { "busy: 引擎正在关闭，请重试清理" }
            instanceLocked().also { calls++ }
        }
        return try { block(current) }
        finally { synchronized(monitor) { calls-- } }
    }

    /** 平台事件专用：引擎不存在或正在关闭时直接跳过，不会把已回收的引擎重新拉起。 */
    fun <T> callIfOpen(block: (Engine) -> T): T? {
        val current = synchronized(monitor) {
            if (closing) return null
            engine?.also { calls++ } ?: return null
        }
        return try { block(current) }
        finally { synchronized(monitor) { calls-- } }
    }

    override suspend fun request(operation: String, payload: String): String = withContext(Dispatchers.IO) {
        val logger = diagnostics?.takeIf { it.state.value.enabled }
        val step = if (logger != null && operation == "tailscale") runCatching {
            Json.parseToJsonElement(payload).jsonObject["op"]?.jsonPrimitive?.content
        }.getOrNull()?.takeIf { it.matches(Regex("[a-z_]+")) } else null
        val remoteStep = if (logger != null) remoteLog?.begin(operation, payload) else null
        if (step != null) logger?.record("tailscale.$step.begin")
        try {
            call { it.request(operation, payload) }.also { result ->
                if (remoteStep != null) remoteLog?.completed(remoteStep, result)
                if (logger != null && operation in setOf("media.snapshot", "media.events")) remoteLog?.mediaCompleted(operation, result)
                if (step != null) {
                    val status = runCatching { Json.parseToJsonElement(result).jsonObject }.getOrNull()
                    logger?.record("tailscale.$step.completed loggedIn=${status?.get("logged_in")} hasLoginUrl=${status?.get("login_url")?.jsonPrimitive?.contentOrNull?.isNotBlank() == true}")
                }
            }
        } catch (failure: Throwable) {
            if (remoteStep != null) remoteLog?.failed(remoteStep, failure)
            if (logger != null && operation.startsWith("media.")) remoteLog?.mediaFailed(operation, payload, failure)
            if (step != null) logger?.record("tailscale.$step.failed\n${failure.stackTraceToString()}")
            throw failure
        }
    }

    private fun instanceLocked(): Engine {
        engine?.let { return it }
        val identity = secrets.read("identity-pkcs8")
        val created = try { beforeLoad(); Engine(identity) }
        catch (_: LinkageError) { error("unavailable: 原生媒体库加载失败，请检查 APK 的 ABI 与绑定版本。") }
        try {
            if (identity == null) {
                val exported = Json.parseToJsonElement(created.request("export_identity", "{}"))
                    .jsonObject.getValue("pkcs8_pem").jsonPrimitive.content
                check(exported.isNotBlank()) { "identity_changed: 引擎未返回身份材料" }
                secrets.write("identity-pkcs8", exported)
            }
            configure(created)
            engine = created
            return created
        } catch (failure: Exception) {
            created.shutdownMedia()
            created.close()
            throw failure
        }
    }

    suspend fun close() = withContext(Dispatchers.IO + NonCancellable) {
        closeQueue.withLock {
            val current = synchronized(monitor) {
                check(resources == 0) { "busy: 媒体授权或平台引用尚未回收，请先停止媒体" }
                engine?.also { closing = true }
            } ?: return@withLock
            // 不等待请求锁：disconnect 先打断仍在等待审批或握手的请求。
            try {
                runCatching { current.request("disconnect", "{}") }
                withTimeout(15_000) {
                    while (synchronized(monitor) { calls != 0 }) {
                        runCatching { current.request("disconnect", "{}") }
                        delay(20)
                    }
                }
                current.shutdownMedia()
            } catch (failure: Throwable) {
                synchronized(monitor) { closing = false }
                throw failure
            }
            try {
                current.close()
            } finally {
                synchronized(monitor) { engine = null; closing = false }
            }
        }
    }

    override fun shutdown() { cleanup.launch { close() } }
}
