// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop

import io.github.chenming0v0.oreach.domain.ENGINE_VERSION
import io.github.chenming0v0.oreach.ffi.EngineException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal object DesktopDiagnostics {
    suspend fun selfTest(
        engine: DesktopEnginePort,
        secrets: DpapiSecretStore,
        paths: DesktopPaths,
    ): JsonObject {
        // 与正式窗口共用 configurePlatformWindows，加载失败必须阻止发布自检通过。
        check(engine.mediaConfigurationError == null) {
            "Windows 媒体组件初始化失败：${engine.mediaConfigurationError}"
        }
        val superScreenReady = engine.prepareSuperScreen()
        val info = response(engine, "info")
        check(info.getValue("version").jsonPrimitive.content == ENGINE_VERSION) { "引擎版本与构建时声明的版本不一致。" }
        check(info.getValue("protocol").jsonPrimitive.content == "ornova/0.2") { "引擎协议版本不匹配。" }
        val initialStatus = response(engine, "status")
        try {
            engine.request("operation_that_does_not_exist", "{}")
            error("未知引擎操作必须失败。")
        } catch (failure: EngineException.Failure) {
            check(failure.code == "unsupported") { "FFI 稳定错误码丢失。" }
            check(failure.detail.isNotBlank() && failure.detail.toByteArray(Charsets.UTF_8).size <= 512) {
                "FFI 诊断字段无效。"
            }
        }
        val testKey = "self-test-${UUID.randomUUID()}"
        val secretValue = UUID.randomUUID().toString()
        withContext(Dispatchers.IO) {
            try {
                secrets.write(testKey, secretValue)
                check(DpapiSecretStore(paths.secrets).read(testKey) == secretValue) { "DPAPI 持久化往返失败。" }
            } finally {
                secrets.delete(testKey)
            }
            check(secrets.read(testKey) == null) { "DPAPI 删除失败。" }
        }
        val peerPaths = DesktopPaths.resolve(paths.data.resolve("diagnostic-peer"))
        val peer = DesktopEnginePort.open(DpapiSecretStore(peerPaths.secrets), peerPaths)
        val connection: JsonObject
        val probe: JsonObject
        try {
            val listener = response(engine, "listen", buildJsonObject {
                put("bind_addr", "127.0.0.1:0")
                put("advertise_addr", "127.0.0.1")
            })
            connection = response(peer, "connect", buildJsonObject {
                put("invite", listener.getValue("invite"))
            })
            check(connection.getValue("status").jsonPrimitive.content == "connected") { "回环握手未连接。" }
            val nonce = "windows-self-test-${UUID.randomUUID()}"
            probe = response(peer, "probe", buildJsonObject { put("message", nonce) })
            check(probe.getValue("message").jsonPrimitive.content == nonce) { "加密消息往返不匹配。" }
            response(peer, "disconnect")
        } finally {
            withContext(Dispatchers.IO) { peer.shutdown() }
        }
        val disconnected = response(engine, "disconnect")
        check(disconnected.getValue("status").jsonPrimitive.content == "idle") { "引擎没有退出连接。" }
        withContext(Dispatchers.IO) { engine.shutdown() }
        val restored = DesktopEnginePort.open(DpapiSecretStore(paths.secrets), paths)
        try {
            val restoredInfo = response(restored, "info")
            check(restoredInfo.getValue("device_id") == info.getValue("device_id")) { "重新加载后设备身份改变。" }
        } finally {
            withContext(Dispatchers.IO) { restored.shutdown() }
        }
        return buildJsonObject {
            put("ok", true)
            put("status", "passed")
            put("mode", "self-test")
            put("version", info.getValue("version"))
            put("javaHome", System.getProperty("java.home"))
            put("nativeLibrary", engine.nativeLibrary.toString())
            put("ffiErrorDetail", true)
            put("mediaPlatformConfigured", true)
            put("superScreenReady", superScreenReady)
            put("dpapiRoundTrip", true)
            put("identityPersistence", true)
            put("info", info)
            put("initialStatus", initialStatus)
            put("connection", connection)
            put("probe", probe)
            put("disconnected", disconnected)
        }
    }

    private suspend fun response(
        engine: DesktopEnginePort,
        operation: String,
        payload: JsonObject = buildJsonObject {},
    ): JsonObject = Json.parseToJsonElement(engine.request(operation, payload.toString())).jsonObject

    fun write(output: Path?, report: JsonObject) {
        val text = report.toString() + "\n"
        if (output == null) {
            println(text)
        } else {
            Files.createDirectories(output.parent)
            Files.writeString(output, text, CREATE_NEW)
        }
    }

    fun failure(error: Throwable): JsonObject = buildJsonObject {
        put("ok", false)
        put("status", "failed")
        put("version", DISPLAY_VERSION)
        put("errorType", error.javaClass.simpleName)
        put("error", message(error))
    }

    fun message(error: Throwable): String {
        // 日志不输出请求载荷或堆栈，身份材料即便进入异常消息也必须移除。
        val mediaDetail = (error as? EngineException.Failure)?.detail?.let { detail ->
            runCatching { Json.parseToJsonElement(detail).jsonObject["error"]?.jsonObject?.get("detail")?.jsonPrimitive?.content }.getOrNull()
        }
        val redacted = (mediaDetail ?: error.message ?: error.javaClass.simpleName)
            .replace(Regex("-----BEGIN [^-]+-----[\\s\\S]*"), "[身份材料已隐藏]")
        return redacted.take(512).takeWhileUtf8(512)
    }

    private fun String.takeWhileUtf8(maxBytes: Int): String {
        var result = this
        while (result.toByteArray(Charsets.UTF_8).size > maxBytes) result = result.dropLast(1)
        return result
    }
}
