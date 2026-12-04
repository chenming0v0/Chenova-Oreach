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
        val deleteAttempts = mutableListOf<String>()
        var failingDeleteKey: String? = null

        override fun read(key: String) = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun delete(key: String) {
            deleteAttempts += key
            if (key == failingDeleteKey) {
                failingDeleteKey = null
                throw Exception("injected SecretStore deletion failure")
            }
            values.remove(key)
        }
    }

    @Test
    fun cancellationBeforeTokenReadStillClearsSelectedProfile() = verifyCancellation(beforeRead = true)

    @Test
    fun cancellationDuringLogoutClearsSelectedProfile() = verifyCancellation()

    @Test
    fun lateRemoteSuccessAfterCancellationStillClearsSelectedProfile() = verifyCancellation(lateSuccess = true)

    @Test
    fun passwordDeleteFailureContinuesLogoutCleanupAndKeepsBothDiagnostics() = runTest {
        val secrets = MemorySecrets()
        val engine = ControlFixture().apply {
            controlOverride = { request ->
                if (request.text("op") == "logout") throw InputFailure("timeout")
                null
            }
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = AccountStore(engine, secrets, this, dispatcher, { 1_000_000 },
            localDevice = LocalDevice("注销测试电脑", "windows"))
        store.saveProfile("注销测试", "https://logout.example", "", "", false)
        advanceUntilIdle()
        val profile = store.state.value.selected ?: error("测试 profile 未保存")
        store.login("logout-user", "logout-password")
        advanceUntilIdle()
        store.pinIdentity(profile.id)
        advanceUntilIdle()

        val before = store.state.value
        assertEquals(profile.id, before.selectedIdentity?.id)
        assertEquals(profile.id, before.displayIdentity?.id)
        assertTrue(before.controls.containsKey(profile.id))
        assertTrue(before.servers.containsKey(profile.id))
        val revision = before.passwordDisplayRevision
        secrets.deleteAttempts.clear()
        secrets.failingDeleteKey = profile.passwordKey

        store.logout()
        advanceUntilIdle()

        val after = store.state.value
        assertEquals(listOf(
            profile.tokenKey,
            profile.passwordKey,
            "expiry-${profile.id}",
            "login-time-${profile.id}",
            "display-identity",
        ), secrets.deleteAttempts)
        assertNull(ProfileRepository(secrets).token(profile))
        assertTrue(ProfileRepository(secrets).password(profile) != null)
        assertNull(ProfileRepository(secrets).expiry(profile))
        assertEquals(0L, ProfileRepository(secrets).loginTime(profile))
        assertEquals(IdentityStatus.SignedOut, after.identities.first { it.id == profile.id }.status)
        assertNull(after.selectedIdentity)
        assertNull(after.displayIdentity)
        assertNull(after.username)
        assertEquals(profile.id, after.selectedId)
        assertFalse(after.hasStoredToken)
        assertNull(after.controls[profile.id])
        assertNull(after.servers[profile.id])
        assertNull(after.pinnedIdentityId)
        assertTrue(after.identityMessage.orEmpty().contains("已恢复自动选择"))
        assertEquals(revision + 1, after.passwordDisplayRevision)
        assertEquals("io", after.notice?.code)
        assertEquals("timeout", after.notice?.remoteCode)
        assertTrue(after.message.orEmpty().contains("本地凭据清理未完整完成"))
        assertTrue(after.message.orEmpty().contains("服务器撤销未确认"))
        assertFalse(after.message.orEmpty().contains("本地账号凭据已清除"))
        assertFalse(after.notice.toString().contains("logout-password"))
        assertEquals(2, engine.calls.count { it.first == "control_plane" && it.second.text("op") == "logout" })

        var passwordResult: PasswordDisplayResult? = null
        store.loadDisplayedPassword(profile.id, revision) { passwordResult = it }
        advanceUntilIdle()
        assertEquals(PasswordDisplayResult.Unavailable, passwordResult)
    }

    private fun verifyCancellation(beforeRead: Boolean = false, lateSuccess: Boolean = false) = runTest {
        val secrets = MemorySecrets()
        val a = ServerProfile("logout-a", "甲", "https://a.example")
        val b = ServerProfile("logout-b", "乙", "https://b.example")
        val repository = ProfileRepository(secrets)
        repository.save(listOf(a, b))
        repository.select(a.id)
        repository.saveToken(a, "token-a")
        repository.saveToken(b, "token-b")
        repository.savePassword(a, "logout-a-password")
        repository.savePassword(b, "logout-b-password")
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
            assertNull(repository.password(a))
            assertEquals("token-b", repository.token(b))
            assertEquals("logout-b-password", repository.password(b))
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
