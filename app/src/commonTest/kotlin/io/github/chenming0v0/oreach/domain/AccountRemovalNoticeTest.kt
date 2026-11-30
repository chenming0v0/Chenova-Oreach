// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import io.github.chenming0v0.oreach.EnginePort
import io.github.chenming0v0.oreach.SecretStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AccountRemovalNoticeTest {
    private class RemovalSecrets : SecretStore {
        val values = mutableMapOf<String, String>()
        val deletedKeys = mutableListOf<String>()
        var failingDeleteKey: String? = null
        var failureCode = "io"

        override fun read(key: String): String? = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun delete(key: String) {
            deletedKeys += key
            if (key == failingDeleteKey) throw InputFailure(failureCode)
            values.remove(key)
        }
    }

    private class RemovalEngine : EnginePort {
        var logoutFailureCode: String? = null
        var logoutResponse = """{"logged_out":true}"""
        var logoutCalls = 0

        override suspend fun request(operation: String, payload: String): String {
            assertEquals("control_plane", operation)
            val request = parseObject(payload)
            assertEquals("logout", request.text("op"))
            logoutCalls += 1
            logoutFailureCode?.let { throw InputFailure(it) }
            return logoutResponse
        }

        override fun shutdown() = Unit
    }

    private data class Fixture(
        val store: AccountStore,
        val profile: ServerProfile,
        val secrets: RemovalSecrets,
        val engine: RemovalEngine,
    )

    private suspend fun TestScope.fixture(engine: RemovalEngine, secrets: RemovalSecrets): Fixture {
        val store = AccountStore(engine, secrets, this, StandardTestDispatcher(testScheduler), { 1_000_000 })
        store.saveProfile("测试服务器", "https://remove.example", "", "", false)
        advanceUntilIdle()
        val profile = store.state.value.selected ?: error("测试 profile 未保存")

        secrets.values[profile.tokenKey] = "test-token-secret"
        secrets.values[profile.passwordKey] = "test-password-secret"
        secrets.values["expiry-${profile.id}"] = "4102444800"
        secrets.values["login-time-${profile.id}"] = "999000"
        secrets.values["registration-paused-${profile.id}"] = "true"
        secrets.values["display-identity"] = profile.id
        store.load()
        advanceUntilIdle()
        assertEquals(profile.id, store.state.value.selectedId)
        assertEquals(profile.id, store.state.value.pinnedIdentityId)
        return Fixture(store, profile, secrets, engine)
    }

    private fun assertOtherCleanupContinued(fixture: Fixture) {
        val profile = fixture.profile
        val secrets = fixture.secrets
        assertTrue(secrets.deletedKeys.containsAll(listOf(
            profile.tokenKey,
            profile.passwordKey,
            "expiry-${profile.id}",
            "login-time-${profile.id}",
            "registration-paused-${profile.id}",
            "display-identity",
        )))
        assertNull(secrets.values[profile.tokenKey])
        assertEquals("test-password-secret", secrets.values[profile.passwordKey])
        assertNull(secrets.values["expiry-${profile.id}"])
        assertNull(secrets.values["login-time-${profile.id}"])
        assertNull(secrets.values["registration-paused-${profile.id}"])
        assertNull(secrets.values["display-identity"])
        assertTrue(ProfileRepository(secrets).load().isEmpty())
        assertEquals("", ProfileRepository(secrets).selected())
        assertTrue(fixture.store.state.value.profiles.isEmpty())
        assertNull(fixture.store.state.value.selectedId)
        assertFalse(fixture.store.state.value.storedProfileIds.contains(profile.id))
    }

    @Test
    fun remoteTimeoutAndPasswordDeleteFailureKeepBothStableCodes() = runTest {
        val engine = RemovalEngine().apply { logoutFailureCode = "timeout" }
        val secrets = RemovalSecrets()
        val fixture = fixture(engine, secrets)
        secrets.failingDeleteKey = fixture.profile.passwordKey

        fixture.store.removeSelected()
        advanceUntilIdle()

        assertEquals(1, engine.logoutCalls)
        assertOtherCleanupContinued(fixture)
        val notice = fixture.store.state.value.notice ?: error("复合失败应保留 Notice")
        assertEquals("io", notice.code)
        assertEquals("timeout", notice.remoteCode)
        val message = fixture.store.state.value.message.orEmpty()
        assertTrue(message.contains("本地清理未完整完成"))
        assertTrue(message.contains("远端撤销未确认"))
        assertFalse(message.contains("已移除本地配置、令牌和密码"))
        assertFalse(notice.toString().contains("test-password-secret"))
        assertFalse(notice.toString().contains("test-token-secret"))
    }

    @Test
    fun localPasswordDeleteFailureUsesItsCodeWithoutRemoteFailure() = runTest {
        val engine = RemovalEngine()
        val secrets = RemovalSecrets()
        val fixture = fixture(engine, secrets)
        secrets.failingDeleteKey = fixture.profile.passwordKey

        fixture.store.removeSelected()
        advanceUntilIdle()

        assertEquals(1, engine.logoutCalls)
        assertOtherCleanupContinued(fixture)
        val notice = fixture.store.state.value.notice ?: error("本地失败应保留 Notice")
        assertEquals("io", notice.code)
        assertNull(notice.remoteCode)
        assertTrue(fixture.store.state.value.message.orEmpty().contains("本地清理未完整完成"))
        assertFalse(fixture.store.state.value.message.orEmpty().contains("远端撤销"))
    }

    @Test
    fun pendingRemoteRevocationAndPasswordDeleteFailureRemainVisibleTogether() = runTest {
        val engine = RemovalEngine().apply {
            logoutResponse = """{"logged_out":true,"remote_revocation":"pending"}"""
        }
        val secrets = RemovalSecrets()
        val fixture = fixture(engine, secrets)
        secrets.failingDeleteKey = fixture.profile.passwordKey

        fixture.store.removeSelected()
        advanceUntilIdle()

        assertOtherCleanupContinued(fixture)
        val notice = fixture.store.state.value.notice ?: error("本地失败应保留 Notice")
        assertEquals("io", notice.code)
        assertNull(notice.remoteCode)
        val message = fixture.store.state.value.message.orEmpty()
        assertTrue(message.contains("本地清理未完整完成"))
        assertTrue(message.contains("远端撤销仍在处理中"))
        assertFalse(message.contains("远端撤销未确认"))
        assertFalse(message.contains("已移除本地配置、令牌和密码"))
    }
}
