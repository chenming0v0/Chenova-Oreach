// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.ffi.Engine
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal class DesktopEnginePort private constructor(
    private val native: Engine,
    val nativeLibrary: Path,
) : EnginePort {
    private val monitor = Any()
    private var closed = false

    override suspend fun request(operation: String, payload: String): String = withContext(Dispatchers.IO) {
        require(operation != "export_identity") { "身份导出仅允许通过本地安全存储路径。" }
        synchronized(monitor) {
            check(!closed) { "引擎已关闭。" }
            native.request(operation, payload)
        }
    }

    override fun shutdown() = synchronized(monitor) {
        if (!closed) {
            closed = true
            try {
                native.shutdown()
            } finally {
                native.close()
            }
        }
    }

    companion object {
        suspend fun open(secrets: DpapiSecretStore): DesktopEnginePort = withContext(Dispatchers.IO) {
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
                    DesktopEnginePort(native, library)
                } catch (failure: Throwable) {
                    try {
                        native.shutdown()
                    } finally {
                        native.close()
                    }
                    throw failure
                }
            }
        }
    }
}
