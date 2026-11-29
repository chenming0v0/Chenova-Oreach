// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.SecretStore
import io.github.chenming0v0.oreach.ffi.Engine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class NativeEnginePort(private val secrets: SecretStore) : EnginePort {
    private val mutex = Mutex()
    private val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var engine: Engine? = null

    override suspend fun request(operation: String, payload: String): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                instance().request(operation, payload)
            } catch (_: LinkageError) {
                throw IllegalStateException("unavailable: oreach_engine 原生调用失败，请检查 APK 的 ABI 与 UniFFI 绑定版本。")
            }
        }
    }

    private fun instance(): Engine {
        engine?.let { return it }
        val identity = secrets.read("identity-pkcs8")
        val created = try {
            Engine(identity)
        } catch (_: LinkageError) {
            throw IllegalStateException("unavailable: 无法加载 oreach_engine，请安装与设备 ABI 匹配的 APK。")
        }
        try {
            if (identity == null) {
                val exported = Json.parseToJsonElement(created.request("export_identity", "{}"))
                    .jsonObject.getValue("pkcs8_pem").jsonPrimitive.content
                check(exported.isNotBlank()) { "identity_changed: 引擎未返回身份材料" }
                secrets.write("identity-pkcs8", exported)
            }
            engine = created
            return created
        } catch (failure: Exception) {
            try { created.shutdown() } finally { created.close() }
            throw failure
        }
    }

    suspend fun close() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = engine
            engine = null
            if (current != null) try { current.shutdown() } finally { current.close() }
        }
    }

    override fun shutdown() { cleanup.launch { close() } }
}
