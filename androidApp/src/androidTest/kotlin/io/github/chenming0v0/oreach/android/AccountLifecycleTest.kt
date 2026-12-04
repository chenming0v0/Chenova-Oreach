// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android

import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.android.security.KeystoreSecretStore
import io.github.chenming0v0.oreach.domain.AccountStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccountLifecycleTest {
    @Test
    fun rotationDuringLogoutClearsOnlySelectedKeystoreToken() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val secrets = KeystoreSecretStore(context)
        val savedProfiles = secrets.read("server-profiles")
        val savedSelection = secrets.read("selected-profile")
        val entered = CompletableDeferred<Unit>()
        // 只控制远端撤销的等待；Activity、AccountStore 和 Keystore 均使用正式实现。
        val remote = object : EnginePort {
            override suspend fun request(operation: String, payload: String): String {
                check(operation == "backend")
                val request = Json.parseToJsonElement(payload).jsonObject
                check(request.getValue("path").jsonPrimitive.content == "/v0/auth/logout")
                check(request.getValue("url").jsonPrimitive.content == "https://a.example")
                entered.complete(Unit)
                awaitCancellation()
            }
            override fun shutdown() = Unit
        }
        try {
            secrets.write("server-profiles", """{"profiles":[{"id":"logout-smoke-a","name":"甲","url":"https://a.example"},{"id":"logout-smoke-b","name":"乙","url":"https://b.example"}]}""")
            secrets.write("selected-profile", "logout-smoke-a")
            secrets.write("profile-logout-smoke-a", "test-token-a")
            secrets.write("profile-logout-smoke-b", "test-token-b")
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var store: AccountStore
                scenario.onActivity { activity ->
                    store = AccountStore(remote, secrets, activity.lifecycleScope, Dispatchers.IO)
                    store.load()
                }
                withTimeout(5000) { while (store.state.value.busy) delay(10) }
                assertTrue(store.state.value.hasStoredToken)
                scenario.onActivity { store.logout() }
                withTimeout(5000) { entered.await() }
                scenario.recreate()
                withTimeout(5000) { while (store.state.value.busy) delay(10) }
                val reopened = KeystoreSecretStore(context)
                assertNull(reopened.read("profile-logout-smoke-a"))
                assertEquals("test-token-b", reopened.read("profile-logout-smoke-b"))
                lateinit var restored: AccountStore
                scenario.onActivity { activity ->
                    restored = AccountStore(remote, reopened, activity.lifecycleScope, Dispatchers.IO)
                    restored.load()
                }
                withTimeout(5000) { while (restored.state.value.busy) delay(10) }
                assertEquals("logout-smoke-a", restored.state.value.selectedId)
                assertFalse(restored.state.value.hasStoredToken)
                assertNull(restored.state.value.username)
            }
        } finally {
            secrets.delete("profile-logout-smoke-a")
            secrets.delete("profile-logout-smoke-b")
            if (savedProfiles == null) secrets.delete("server-profiles") else secrets.write("server-profiles", savedProfiles)
            if (savedSelection == null) secrets.delete("selected-profile") else secrets.write("selected-profile", savedSelection)
        }
    }
}
