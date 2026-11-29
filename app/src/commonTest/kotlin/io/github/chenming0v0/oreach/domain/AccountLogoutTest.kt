// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.SecretStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AccountLogoutTest {
    private class MemorySecrets : SecretStore {
        private val values = mutableMapOf<String, String>()
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun delete(key: String) { values.remove(key) }
    }

    @Test
    fun cancellationBeforeTokenReadStillClearsSelectedProfile() = verifyCancellation(beforeRead = true)

    @Test
    fun cancellationDuringLogoutClearsSelectedProfile() = verifyCancellation()

    @Test
    fun lateRemoteSuccessAfterCancellationStillClearsSelectedProfile() = verifyCancellation(lateSuccess = true)

    private fun verifyCancellation(beforeRead: Boolean = false, lateSuccess: Boolean = false) = runTest {
        val secrets = MemorySecrets()
        val a = ServerProfile("logout-a", "甲", "https://a.example")
        val b = ServerProfile("logout-b", "乙", "https://b.example")
        val repository = ProfileRepository(secrets)
        repository.save(listOf(a, b))
        repository.select(a.id)
        repository.saveToken(a, "token-a")
        repository.saveToken(b, "token-b")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var remoteCompleted = false
        val engine = object : EnginePort {
            override suspend fun request(operation: String, payload: String): String {
                if (operation == "control_plane") {
                    assertEquals("logout", parseObject(payload).text("op"))
                    assertEquals(a.id, parseObject(payload).text("profile_id"))
                    return """{"logged_out":true}"""
                }
                assertEquals("backend", operation)
                val request = parseObject(payload)
                assertEquals(a.url, request.text("url"))
                assertEquals("/v0/auth/logout", request.text("path"))
                assertEquals("token-a", request.text("token"))
                entered.complete(Unit)
                if (lateSuccess) withContext(NonCancellable) { release.await() } else release.await()
                remoteCompleted = true
                return "{}"
            }
            override fun shutdown() = Unit
        }
        val pageJob = Job()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val storageDispatcher = StandardTestDispatcher(testScheduler)
        val store = AccountStore(engine, secrets, CoroutineScope(dispatcher + pageJob), storageDispatcher)
        try {
            store.load(); advanceUntilIdle()
            assertTrue(store.state.value.hasStoredToken)
            store.logout()
            if (!beforeRead) {
                runCurrent()
                assertTrue(entered.isCompleted)
                assertTrue(store.state.value.busy)
            }
            pageJob.cancel()
            release.complete(Unit)
            advanceUntilIdle()
            assertTrue(pageJob.isCompleted)
            assertEquals(!beforeRead, entered.isCompleted)
            assertEquals(lateSuccess, remoteCompleted)
            assertNull(repository.token(a))
            assertEquals("token-b", repository.token(b))
            assertFalse(store.state.value.busy)
            assertFalse(store.state.value.hasStoredToken)
            assertNull(store.state.value.username)
            val restored = AccountStore(engine, secrets, this, dispatcher)
            restored.load(); advanceUntilIdle()
            assertEquals(a.id, restored.state.value.selectedId)
            assertFalse(restored.state.value.hasStoredToken)
        } finally { pageJob.cancel() }
    }
}
