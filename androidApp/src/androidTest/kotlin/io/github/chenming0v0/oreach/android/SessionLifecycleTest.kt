// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.chenming0v0.oreach.android.permissions.SessionPermissions
import io.github.chenming0v0.oreach.android.service.SessionService
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SessionLifecycleTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val app get() = context.applicationContext as OreachApplication
    private fun field(json: String, key: String) = Json.parseToJsonElement(json).jsonObject.getValue(key).jsonPrimitive.content

    @Test
    fun statusAndCancelDoNotWaitForHandshake() = runBlocking {
        grantLan()
        ActivityScenario.launch(MainActivity::class.java).use {
            HeldUdpPeer().use { peer ->
                val caller = async { runCatching { app.sessions.request("connect", buildJsonObject { put("invite", peer.invite) }.toString()) } }
                try {
                    withTimeout(5000) { peer.entered.await() }
                    withTimeout(2000) { assertEquals("connecting", field(app.sessions.request("status", "{}"), "status")) }
                    withTimeout(2000) { app.sessions.request("disconnect", "{}") }
                    withTimeout(5000) { assertTrue(caller.await().isFailure) }
                } finally { peer.resumeHandshake(); app.sessions.request("disconnect", "{}") }
            }
        }
    }

    @Test
    fun rotationDuringHandshakeKeepsApplicationSession() = runBlocking {
        grantLan()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            HeldUdpPeer().use { peer ->
                lateinit var caller: Deferred<String>
                scenario.onActivity { activity ->
                    caller = activity.lifecycleScope.async {
                        app.sessions.request("connect", buildJsonObject { put("invite", peer.invite) }.toString())
                    }
                }
                try {
                    withTimeout(5000) { peer.entered.await() }
                    assertFalse(caller.isCompleted)
                    assertTrue(serviceRunning())
                    scenario.recreate()
                    assertTrue("旧 Activity 的等待应被取消", caller.isCancelled)
                    peer.resumeHandshake()
                    withTimeout(12000) {
                        assertEquals("connected", field(app.sessions.request("status", "{}"), "status"))
                        val probe = app.sessions.request("probe", """{"message":"rotation-during-handshake"}""")
                        assertEquals("rotation-during-handshake", field(probe, "message"))
                    }
                    assertTrue(serviceRunning())
                    peer.assertHealthy()
                } finally {
                    peer.resumeHandshake()
                    app.sessions.request("disconnect", "{}")
                }
            }
        }
    }

    @Test
    fun explicitStopDuringHandshakeRejectsLateSuccess() = runBlocking {
        grantLan()
        ActivityScenario.launch(MainActivity::class.java).use {
            HeldUdpPeer().use { peer ->
                val caller = async {
                    runCatching { app.sessions.request("connect", buildJsonObject { put("invite", peer.invite) }.toString()) }
                }
                try {
                    withTimeout(5000) { peer.entered.await() }
                    assertTrue(serviceRunning())
                    app.sessions.stop()
                    peer.resumeHandshake()
                    withTimeout(12000) {
                        assertTrue("明确停止后不能接受迟到成功", caller.await().isFailure)
                        assertEquals("idle", field(app.sessions.request("status", "{}"), "status"))
                        while (serviceRunning()) delay(50)
                    }
                    peer.assertHealthy()
                } finally {
                    peer.resumeHandshake()
                    app.sessions.request("disconnect", "{}")
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun serviceRunning(): Boolean = (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
        .getRunningServices(Int.MAX_VALUE).any { it.service.className == SessionService::class.java.name }

    private fun grantLan() {
        if (Build.VERSION.SDK_INT >= 37) instrumentation.uiAutomation.grantRuntimePermission(
            context.packageName, SessionPermissions.LOCAL_NETWORK,
        )
    }
}
