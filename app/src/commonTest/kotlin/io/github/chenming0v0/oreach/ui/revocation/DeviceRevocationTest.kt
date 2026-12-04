// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.ui.revocation

import io.github.chenming0v0.oreach.SecretStore
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class DeviceRevocationTest {
    @Test fun onlyMatchingBackendRegistrationGrantsRevocation() {
        val value = revocationSnapshot()
        val a = assertNotNull(value.deviceRevocationTarget(revocationKey))
        val b = assertNotNull(value.deviceRevocationTarget(SavedDevice("same", "", "b").trustKey))
        assertNotEquals(a.key, b.key)
        assertEquals("account-a", a.accountId); assertEquals("account-b", b.accountId)
        val favorite = SavedDevice("saved-only", "收藏设备", "a", favorite = true)
        assertNull(value.copy(library = DeviceLibraryState(listOf(favorite))).deviceRevocationTarget(favorite.trustKey))
        assertNull(value.deviceRevocationTarget(SavedDevice("same", "", TAILSCALE_IDENTITY).trustKey))
        assertNull(value.deviceRevocationTarget(SavedDevice("same", "").trustKey))
        assertNull(value.copy(nowMillis = 2_000_000).deviceRevocationTarget(a.key))
        assertNull(value.copy(account = value.account.copy(identities = emptyList())).deviceRevocationTarget(a.key))
        assertNull(value.copy(account = value.account.copy(controls = value.account.controls +
            ("a" to value.account.controls.getValue("a").copy(accountId = "other-account")))).deviceRevocationTarget(a.key))
        assertNull(value.copy(account = value.account.copy(controls = emptyMap())).deviceRevocationTarget(a.key))
        assertNull(value.copy(account = value.account.copy(servers = value.account.servers +
            ("a" to value.account.servers.getValue("a").copy(notice = Notice("network", "刷新失败"))))).deviceRevocationTarget(a.key))
    }

    @Test fun completionRequiresTheRealUpdatedListOrPausedLocalRegistration() {
        val value = revocationSnapshot()
        val remote = value.deviceRevocationTarget(revocationKey)!!
        assertIs<UiResult.Unavailable>(remote.result(value.account.copy(message = "已提交")))
        val updated = value.afterRevocation(remote)
        assertIs<UiResult.Completed>(remote.result(updated.account))
        assertNotNull(updated.deviceRevocationTarget(SavedDevice("same", "", "b").trustKey))
        assertIs<UiResult.Unavailable>(remote.result(updated.account.copy(notice = Notice("network", "刷新失败"))))
        val local = value.deviceRevocationTarget(SavedDevice("local", "", "a").trustKey)!!
        assertTrue(local.isLocal)
        assertTrue(local.impact.contains("暂停自动注册"))
        assertIs<UiResult.Unavailable>(local.result(value.account.copy(servers = value.account.servers - "a")))
        val paused = value.account.copy(servers = value.account.servers - "a", controls = value.account.controls - "a",
            pausedProfileIds = setOf("a"), message = "本机注册与授权已关闭，服务器撤销处理中。")
        assertTrue(assertIs<UiResult.Completed>(local.result(paused)).message.contains("处理中"))
    }

    @Test fun runtimeUsesTheChosenProfileAndKeepsFailureRetryAndPendingLocalResult() = runTest {
        val engine = ControlFixture()
        val removed = mutableSetOf<String>()
        var failRevoke = true
        var staleList = true
        engine.controlOverride = { request ->
            val id = request.text("profile_id").orEmpty()
            when (request.text("op")) {
                "list" -> {
                    val peer = if (id in removed && !staleList) "" else
                        """,{"device_id":"$CONTROL_PEER","display_name":"伙伴","platform":"windows","online":true,"accepting_sessions":true,"lease_expires_at":1090}"""
                    """{"items":[{"device_id":"$CONTROL_LOCAL","display_name":"本机","platform":"windows","online":true,"accepting_sessions":true,"lease_expires_at":1090}$peer]}"""
                }
                "revoke" -> {
                    if (failRevoke) throw InputFailure("unavailable")
                    if (request.text("device_id") == CONTROL_LOCAL) {
                        engine.registered.remove(id)
                        """{"revoked":true,"remote_revocation":"pending"}"""
                    } else { removed += id; """{"revoked":true}""" }
                }
                else -> null
            }
        }
        var now = 1_000_000L
        val runtime = UiRuntime(engine, MemorySecrets(), this, localDevice = LocalDevice("测试机", "windows"), clock = { now })
        try {
            runtime.accounts.load(); runtime.accounts.state.first { !it.busy }
            suspend fun login(name: String): String {
                assertIs<UiResult.Completed>(runtime.dispatch(UiAction.SaveProfile(name, "https://$name.example")))
                val id = runtime.state.value.account.selectedId!!
                assertIs<UiResult.Completed>(runtime.dispatch(UiAction.Login(id, "alice", "password")))
                return id
            }
            val a = login("a"); val b = login("b")
            val target = runtime.state.value.deviceRevocationTarget(SavedDevice(CONTROL_PEER, "", a).trustKey)!!
            fun revokes() = engine.calls.filter { it.first == "control_plane" && it.second.text("op") == "revoke" }
            assertIs<UiResult.Unavailable>(runtime.dispatch(UiAction.RevokeDevice(target, false)))
            assertIs<UiResult.Unavailable>(runtime.dispatch(UiAction.RevokeDevice(target.copy(accountId = "other"), true)))
            assertTrue(revokes().isEmpty())
            assertIs<UiResult.Unavailable>(runtime.dispatch(UiAction.RevokeDevice(target, true)))
            assertNotNull(runtime.state.value.deviceRevocationTarget(target.key))
            failRevoke = false
            assertIs<UiResult.Unavailable>(runtime.dispatch(UiAction.RevokeDevice(target, true)))
            staleList = false
            assertIs<UiResult.Completed>(runtime.dispatch(UiAction.RevokeDevice(target, true)))
            assertTrue(revokes().all { it.second.text("profile_id") == a && it.second.text("device_id") == CONTROL_PEER })
            assertNull(runtime.state.value.deviceRevocationTarget(target.key))
            assertNotNull(runtime.state.value.deviceRevocationTarget(SavedDevice(CONTROL_PEER, "", b).trustKey))
            val local = runtime.state.value.deviceRevocationTarget(SavedDevice(CONTROL_LOCAL, "", a).trustKey)!!
            val result = assertIs<UiResult.Completed>(runtime.dispatch(UiAction.RevokeDevice(local, true)))
            assertTrue(result.message.contains("处理中"))
            assertTrue(a in runtime.state.value.account.pausedProfileIds)
            assertFalse(a in runtime.state.value.account.controls)
            assertFalse(a in runtime.state.value.account.servers)
            val pending = runtime.state.value.deviceRevocationTarget(SavedDevice(CONTROL_PEER, "", b).trustKey)!!
            val count = revokes().size
            runtime.accountGate.lock()
            val queued = async { runtime.dispatch(UiAction.RevokeDevice(pending, true)) }
            runCurrent()
            now = 6_000_000
            runtime.accountGate.unlock()
            assertIs<UiResult.Unavailable>(queued.await())
            assertEquals(count, revokes().size)
        } finally { runtime.dispose() }
    }

    private class MemorySecrets : SecretStore {
        private val values = mutableMapOf<String, String>()
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun delete(key: String) { values.remove(key) }
    }
}
