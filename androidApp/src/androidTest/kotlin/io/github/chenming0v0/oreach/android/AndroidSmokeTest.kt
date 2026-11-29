// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android

import android.content.Intent
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.chenming0v0.oreach.android.permissions.SessionPermissions
import io.github.chenming0v0.oreach.android.security.KeystoreSecretStore
import io.github.chenming0v0.oreach.android.service.SessionService
import io.github.chenming0v0.oreach.ffi.Engine
import io.github.chenming0v0.oreach.ffi.EngineException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class AndroidSmokeTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val app get() = context.applicationContext as OreachApplication
    private fun field(json: String, key: String) = Json.parseToJsonElement(json).jsonObject.getValue(key).jsonPrimitive.content

    @Test
    fun nativePageSizeMatchesCloudDevice() {
        val expected = InstrumentationRegistry.getArguments().getString("expectedPageSize")?.toLong()
            ?: error("缺少云端预期页大小")
        val actual = android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE)
        instrumentation.sendStatus(0, android.os.Bundle().apply { putString("page_size", actual.toString()) })
        assertEquals(expected, actual)
    }

    @Test
    fun nativeIdentitySurvivesEngineRestart() = runBlocking {
        val first = NativeEnginePort(app.secrets)
        val info = first.request("info", "{}")
        assertEquals("0.1.0-control2.1", field(info, "version"))
        assertEquals("ornova/0.2", field(info, "protocol"))
        assertNotNull(Json.parseToJsonElement(info).jsonObject["capabilities"])
        first.close()
        val second = NativeEnginePort(app.secrets)
        try {
            assertEquals(field(info, "device_id"), field(second.request("info", "{}"), "device_id"))
            try {
                second.request("operation_that_does_not_exist", "{}")
                fail("未知操作必须失败")
            } catch (failure: EngineException.Failure) {
                assertEquals("unsupported", failure.code)
                assertTrue(failure.detail.isNotBlank())
                assertTrue(failure.detail.toByteArray(Charsets.UTF_8).size <= 512)
                assertTrue(failure.message.orEmpty().contains("unsupported"))
            }
        } finally { second.close() }
    }

    @Test
    fun encryptedStoreIsolatedAndAuthenticated() {
        val store = KeystoreSecretStore(context)
        val keyA = "profile-smoke-a"
        val keyB = "profile-smoke-b"
        try {
            store.write(keyA, "smoke-token-a")
            store.write(keyB, "smoke-token-b")
            assertEquals("smoke-token-a", KeystoreSecretStore(context).read(keyA))
            assertEquals("smoke-token-b", store.read(keyB))
            fun path(key: String): java.io.File {
                val name = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                return java.io.File(context.noBackupFilesDir, "secrets-v1/$name.bin")
            }
            assertFalse(path(keyA).readBytes().toString(Charsets.ISO_8859_1).contains("smoke-token-a"))
            path(keyB).writeBytes(path(keyA).readBytes())
            try {
                store.read(keyB)
                fail("不同存储键的密文不得互换")
            } catch (_: IllegalStateException) { /* GCM AAD 必须阻止跨配置替换。 */ }
            store.delete(keyA)
            assertNull(store.read(keyA))
        } finally { store.delete(keyA); store.delete(keyB) }
    }

    @Test
    fun directEncryptedRoundTrip() = runBlocking {
        grantLan()
        withContext(Dispatchers.IO) {
            val listener = Engine(null)
            val client = Engine(null)
            try {
                val invite = field(listener.request("listen", """{"bind_addr":"127.0.0.1:0","advertise_addr":"127.0.0.1"}"""), "invite")
                val response = client.request("connect", kotlinx.serialization.json.buildJsonObject {
                    put("invite", kotlinx.serialization.json.JsonPrimitive(invite))
                }.toString())
                assertEquals("connected", field(response, "status"))
                val probe = client.request("probe", """{"message":"android-uniffi-smoke"}""")
                assertEquals("android-uniffi-smoke", field(probe, "message"))
                assertTrue(field(probe, "rtt_ms").toDouble() >= 0)
                assertEquals("idle", field(client.request("disconnect", "{}"), "status"))
            } finally {
                client.shutdown(); client.close()
                listener.shutdown(); listener.close()
            }
        }
    }

    @Test
    fun deniedLanStopsBeforeService() = runBlocking {
        if (Build.VERSION.SDK_INT < 37) return@runBlocking
        // CI 启动测试前已撤销权限；测试过程中撤销会终止目标进程。
        assertEquals(android.content.pm.PackageManager.PERMISSION_DENIED,
            context.checkSelfPermission(SessionPermissions.LOCAL_NETWORK))
        ActivityScenario.launch(MainActivity::class.java).use {
            try {
                app.sessions.request("listen", """{"bind_addr":"127.0.0.1:0"}""")
                fail("未授权时不得启动监听")
            } catch (_: SecurityException) { /* 真实权限拒绝必须向上反馈。 */ }
            try {
                app.sessions.request("backend", """{"url":"https://192.168.1.2","method":"GET","path":"/v0/health"}""")
                fail("私网 HTTPS 后端也必须经过权限门控")
            } catch (_: SecurityException) { /* 拒绝发生在原生网络请求之前。 */ }
            assertEquals("idle", field(app.sessions.request("status", "{}"), "status"))
        }
    }

    @Test
    fun foregroundSurvivesRotationAndStopsFromNotification() = runBlocking {
        grantLan()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            app.sessions.request("listen", """{"bind_addr":"127.0.0.1:0","advertise_addr":"127.0.0.1"}""")
            try {
                scenario.recreate()
                assertEquals("listening", field(app.sessions.request("status", "{}"), "status"))
                context.startService(Intent(context, SessionService::class.java).setAction(SessionService.ACTION_STOP))
                withTimeout(15000) {
                    while (field(app.sessions.request("status", "{}"), "status") != "idle") delay(100)
                }
            } finally { app.sessions.request("disconnect", "{}") }
        }
    }

    private fun grantLan() {
        if (Build.VERSION.SDK_INT >= 37) instrumentation.uiAutomation.grantRuntimePermission(
            context.packageName, SessionPermissions.LOCAL_NETWORK,
        )
    }
}
