// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopDeviceReadinessTest {
    private val device = DesktopDevice("key", "同名设备", "android", online = true, via = listOf("official"),
        did = "id", profileId = "official", accepting = true)

    @Test fun controlLabelUsesPlatformAndKeepsUnknownTargetsNeutral() {
        assertTrue(device.canRequestControl)
        assertEquals("控制手机", device.controlLabel)
        assertEquals("进入桌面", device.copy(os = "win").controlLabel)
        assertEquals("连接设备", device.copy(os = "unknown").controlLabel)
    }

    @Test fun localOfflineAndNonListeningTargetsHaveNoControlOrViewEntry() {
        for (unavailable in listOf(device.copy(local = true), device.copy(online = false),
            device.copy(accepting = false), device.copy(accepting = null))) {
            assertFalse(unavailable.canRequestControl)
            assertNotNull(unavailable.connectionHint(UiSnapshot()))
        }
        assertEquals("远控未就绪", device.copy(accepting = false).statusLabel)
    }

    @Test fun tailnetSameAccountOnlineUsesNormalLabelsAndReadiness() {
        val node = device.copy(profileId = TAILSCALE_IDENTITY, via = listOf("ts"), os = "win",
            assistanceUnknown = false, accepting = true)
        assertEquals("在线", node.statusLabel)
        assertEquals("进入桌面", node.controlLabel)
        assertEquals("控制手机", node.copy(os = "android").controlLabel)
        assertEquals("连接设备", node.copy(os = "unknown").controlLabel)
        assertTrue(node.canRequestControl)
        assertFalse(node.copy(accepting = false).canRequestControl)
        assertFalse(node.copy(local = true).canRequestControl)
        assertFalse(node.copy(online = false).canRequestControl)
        assertFalse(node.copy(accepting = null).canRequestControl)
    }

    @Test fun incompleteNodeAndForeignAccountGiveDifferentAdvice() {
        fun reason(sameAccount: Boolean?): String? {
            val peer = TailscalePeer("node", "同名设备", emptyList(), true, "unknown", null, null, sameAccount)
            val snapshot = UiSnapshot(tailscale = TailscaleState(loggedIn = true, selfId = "local", peers = listOf(peer)))
            val node = snapshot.desktopDevices().single { !it.local }
            assertFalse(node.canRequestControl)
            return node.connectionHint(snapshot)
        }
        assertTrue(reason(true).orEmpty().contains("节点信息不完整"))
        assertTrue(reason(false).orEmpty().contains("不同的 Tailscale 账号"))
        assertTrue(reason(null).orEmpty().contains("未确认同一 Tailscale 账号"))
    }

    @Test fun staleCallbacksCannotStartControlOrViewAfterRefresh() = runTest {
        val mobile = RemoteDevice("official", "phone", "同名设备", "android", true, true, 2000)
        val profile = ServerProfile("official", "官方", "https://official.example", source = IdentitySource.Official)
        val control = ControlProfile(profile.id, profile.source, profile.url, "instance", "account", "desktop",
            true, 2000, 0, 2000, 2000, emptyList())
        fun snapshot(accepting: Boolean) = UiSnapshot(nowMillis = 1_000_000, account = AccountState(now = 1000,
            profiles = listOf(profile), controls = mapOf(profile.id to control),
            identities = listOf(LoginIdentity("official", IdentitySource.Official, "官方", "alice", "account", 1, 2000)),
            servers = mapOf("official" to ServerSnapshot(devices = listOf(mobile.copy(acceptingSessions = accepting))))))
        val actions = object : UiActions {
            override val state = MutableStateFlow(snapshot(true))
            override suspend fun dispatch(action: UiAction): UiResult = error("Unexpected action: $action")
        }
        val model = DesktopModel(this, actions)
        model.applySnapshot(actions.state.value)
        val before = model.devices.single()
        assertTrue(before.canRequestControl)
        actions.state.value = snapshot(false)
        model.applySnapshot(actions.state.value)
        for (mode in listOf("control", "view")) {
            model.connectFromDetail(before, mode)
            assertEquals(model.devices.single().connectionHint(model.snapshot), model.toastMessage)
        }
    }
}
