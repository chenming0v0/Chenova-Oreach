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
