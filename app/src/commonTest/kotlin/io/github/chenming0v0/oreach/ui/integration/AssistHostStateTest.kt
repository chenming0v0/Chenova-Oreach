// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*
import kotlin.test.*

class AssistHostStateTest {
    private val owner = AssistOwner("official", "first", "device", "instance")

    @Test fun disablingDropsSecretsAndKeepsOnlyPublicPresentation() {
        val custom = "MixedCase42"
        val panel = AssistHostState(owner) { request, done ->
            assertEquals(owner, request.owner)
            if (request.disable) {
                assertNull(request.custom)
                done(UiResult.Completed(""))
            } else done(UiResult.Completed("", assistCode = AssistCode("TEMP123456", 2000, "123456789", request.custom)))
        }
        panel.request(false, custom)
        assertEquals("使用 网易UU远程 即可对我发起远程协助\n设备ID：123456789\n设备验证码：TEMP123456", panel.invitation?.invitation())
        panel.request(true)
        assertNull(panel.invitation)
        assertEquals("123456789", panel.publicId)
        assertEquals(AssistMode.Both, panel.mode)
    }

    @Test fun pendingSwitchNeverPublishesCredentialsOrReplaysFailure() {
        val requests = mutableListOf<UiAction.IssueAssistCode>()
        lateinit var reply: (UiResult) -> Unit
        val panel = AssistHostState(owner) { action, done -> requests += action; reply = done }
        panel.request(false)
        assertTrue(panel.checked)
        assertTrue(panel.busy)
        assertNull(panel.invitation)
        assertNull(panel.publicId)
        panel.request(false)
        reply(UiResult.Unavailable("协助服务不可用"))
        assertFalse(panel.busy)
        assertFalse(panel.checked)
        assertEquals("协助服务不可用", panel.error)
        assertEquals(1, requests.size)
        panel.request(false)
        assertNull(panel.error)
        reply(UiResult.Completed("", assistCode = AssistCode("TEMP123456", 2000, "123456789")))
        assertNotNull(panel.invitation)
        panel.request(true)
        assertFalse(panel.checked)
        assertNull(panel.invitation)
        reply(UiResult.Unavailable("请求超时"))
        assertTrue(panel.checked)
        assertFalse(panel.busy)
        assertNull(panel.invitation)
        assertTrue(panel.error.orEmpty().contains("关闭未确认"))
        panel.request(false)
        panel.request(true)
        reply(UiResult.Completed(""))
        assertFalse(panel.checked)
        assertNull(panel.error)
        assertEquals(listOf(false, false, true, true), requests.map { it.disable })
    }

    @Test fun failedRotationCannotExposeTheOldCode() {
        lateinit var reply: (UiResult) -> Unit
        val panel = AssistHostState(owner) { _, done -> reply = done }
        panel.request(false)
        reply(UiResult.Completed("", assistCode = AssistCode("TEMP123456", 2000, "123456789")))
        panel.request(false)
        assertNull(panel.invitation)
        reply(UiResult.Unavailable("请求超时"))
        assertTrue(panel.checked)
        assertNotNull(panel.error)
        assertNull(panel.invitation)
        assertEquals("123456789", panel.publicId)
    }

    @Test fun onlyTheCurrentLoginCanPublishHostCredentials() {
        val profile = ControlProfile("official", IdentitySource.Official, "https://example.org", owner.instance, owner.account, owner.device,
            true, 2000, 2000, 2000, 2000, emptyList())
        val login = LoginIdentity(owner.profile, profile.source, "官方", "alice", owner.account, 1, 1500)
        val state = AccountState(controls = mapOf(owner.profile to profile), identities = listOf(login))
        lateinit var action: UiAction.IssueAssistCode
        val panel = AssistHostState(owner, profile.expiresAt) { queued, _ -> action = queued }
        panel.request(false, "Example42", customOnly = true)
        assertEquals(profile.expiresAt, action.registrationExpiresAt)
        assertEquals(profile, state.assistHostFor(action, 1000))
        val registeredAgain = state.copy(controls = mapOf(owner.profile to profile.copy(expiresAt = 2500)))
        assertNull(registeredAgain.assistHostFor(action, 1000))
        assertNull(state.assistHostFor(action, 1500))
        assertNull(state.copy(identities = listOf(login.copy(accountId = "other"))).assistHostFor(action, 1000))
        assertNull(state.copy(pausedProfileIds = setOf(owner.profile)).assistHostFor(action, 1000))
        assertNull(state.assistHostFor(UiAction.IssueAssistCode(owner.profile, owner = owner.copy(instance = "other")), 1000))
    }

    @Test fun hostingErrorsDoNotDescribeARemoteSessionOrInvitation() {
        val oldEngine = noticeForCode("not_found").assistHostFailure()
        assertEquals(noticeForCode("assistance_unavailable").assistHostFailure(), oldEngine)
        assertEquals("assistance_unavailable", oldEngine.code)
        assertFalse(oldEngine.reason.contains("会话"))
        assertFalse(noticeForCode("timeout").assistHostFailure().reason.contains("邀请"))
        assertTrue(noticeForCode("device_offline").assistHostFailure().reason.contains("本机"))
    }

    @Test fun leaseRenewalKeepsAnInvitationButReregistrationRetiresIt() {
        val profile = ControlProfile(owner.profile, IdentitySource.Official, "https://example.org", owner.instance, owner.account, owner.device,
            true, 2000, 2000, 2000, 1200, emptyList())
        fun snapshot(current: ControlProfile) = UiSnapshot(nowMillis = 1_000_000L, account = AccountState(
            controls = mapOf(owner.profile to current),
            identities = listOf(LoginIdentity(owner.profile, profile.source, "官方", "alice", owner.account, 1, 2000))))
        lateinit var reply: (UiResult) -> Unit
        val panel = AssistHostState(owner, profile.expiresAt) { _, done -> reply = done }
        panel.request(false)
        val issued = UiResult.Completed("", assistCode = AssistCode("TEMP123456", 1100, "123456789"))
        reply(issued)
        assertSame(panel, panel.reconcileHost(snapshot(profile.copy(leaseExpiresAt = 1300))) { _, _ -> error("不能自动签发") })
        assertNotNull(panel.invitation)
        panel.request(false)
        val next = assertNotNull(panel.reconcileHost(snapshot(profile.copy(expiresAt = 2500))) { _, _ -> error("不能自动签发") })
        reply(issued)
        assertFalse(next.checked)
        assertNull(panel.invitation)
        assertNull(next.invitation)
    }

    @Test fun accountChangeRejectsLateIssueAndClearsPublicId() {
        lateinit var reply: (UiResult) -> Unit
        val first = AssistHostState(owner) { _, done -> reply = done }
        first.request(false)
        val issued = UiResult.Completed("", assistCode = AssistCode("TEMP123456", 2000, "123456789"))
        reply(issued)
        first.request(false)
        val profile = ControlProfile("official", IdentitySource.Official, "https://example.org", "instance", "second", "device",
            true, 2000, 2000, 2000, 2000, emptyList())
        val snapshot = UiSnapshot(nowMillis = 1000000, account = AccountState(controls = mapOf("official" to profile),
            identities = listOf(LoginIdentity("official", IdentitySource.Official, "官方", "bob", "second", 1, 2000))))
        val second = assertNotNull(first.reconcileHost(snapshot) { _, _ -> error("切换账号不能自动签发") })
        reply(issued)
        assertNull(first.publicId)
        assertNull(first.invitation)
        assertNull(second.publicId)
        assertNull(second.invitation)
    }
}
