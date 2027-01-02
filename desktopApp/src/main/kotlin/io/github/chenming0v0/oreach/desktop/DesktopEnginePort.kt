// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.ffi.Engine
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal class DesktopEnginePort private constructor(
    private val native: Engine,
    val nativeLibrary: Path,
) : EnginePort {
    private val monitor = Object()
    private val shutdownGate = Any()
    private val recovery = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val connectivityRestored = recovery.asSharedFlow()
    private var closing = false
    private var closed = false
    private var calls = 0

    fun resumeConnectivity() { recovery.tryEmit(Unit) }
    override var tailscaleConfigured: Boolean = false
        private set
    var platformNotices: List<String> = emptyList()
        private set
    var officialServer: io.github.chenming0v0.oreach.domain.ServerProfile? = null
        private set
    var mediaConfigurationError: String? = null
        private set

    /** 锁仅保护借用计数，网络等待和安全存储回调期间可并发取消。 */
    internal suspend fun <T> mediaCall(body: (Engine) -> T): T = withContext(Dispatchers.IO) { borrow(body) }
    private fun <T> borrow(body: (Engine) -> T): T {
        synchronized(monitor) { check(!closed && !closing) { "引擎正在关闭。" }; calls++ }
        return try { body(native) } finally {
            synchronized(monitor) { calls--; monitor.notifyAll() }
        }
    }
    override suspend fun request(operation: String, payload: String): String = withContext(Dispatchers.IO) {
        require(operation != "export_identity") { "身份导出仅允许通过本地安全存储路径。" }
        borrow { it.request(operation, payload) }
    }
    internal suspend fun prepareSuperScreen(): Boolean = mediaCall { it.mediaSuperScreenPrepare() }
    override fun shutdown() = synchronized(shutdownGate) shutdown@{
        synchronized(monitor) { if (closed) return@shutdown; closing = true }
        // 先唤醒并join原生工作；失败保留绑定对象和HWND，下一次关闭可重试。
        native.shutdownMedia()
        val deadline = System.nanoTime() + 5_000_000_000L
        synchronized(monitor) {
            while (calls != 0) {
                check(System.nanoTime() < deadline) { "仍有引擎请求等待回收，请重试关闭。" }
                monitor.wait(20)
            }
            native.close()
            closed = true
        }
    }

    companion object {
        suspend fun open(secrets: DpapiSecretStore, paths: DesktopPaths): DesktopEnginePort = withContext(Dispatchers.IO) {
            val library = NativeEngineLoader.configure()
            secrets.withIdentityLock {
                val identity = secrets.read("identity-pkcs8")
                val native = Engine(identity)
                try {
                    if (identity == null) {
                        val exported = Json.parseToJsonElement(native.request("export_identity", "{}"))
                        val pem = exported.jsonObject.getValue("pkcs8_pem").jsonPrimitive.content
                        check(pem.isNotBlank()) { "引擎返回空身份材料。" }
                        secrets.write("identity-pkcs8", pem)
                    }
                    DesktopEnginePort(native, library).also { port ->
                        val setup = DesktopPlatformConfiguration.configure(native, library, paths)
                        port.platformNotices = setup.notices
                        port.officialServer = setup.officialServer
                        port.tailscaleConfigured = setup.tailscaleConfigured
                        port.mediaConfigurationError = runCatching {
                            native.configurePlatformWindows(
                                DesktopPlatformConfiguration.installRoot(library).toString(), paths.data.toRealPath().toString(),
                                library.toString(), DesktopMediaSecrets(secrets),
                            )
                        }.exceptionOrNull()?.let(DesktopDiagnostics::message)
                    }
                } catch (failure: Throwable) {
                    native.shutdownMedia()
                    native.close()
                    throw failure
                }
            }
        }
    }
}
