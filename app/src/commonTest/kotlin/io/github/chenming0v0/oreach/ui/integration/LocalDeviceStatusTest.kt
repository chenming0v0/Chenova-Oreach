// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*
import kotlin.test.*

class LocalDeviceStatusTest {
    private val profile = ServerProfile("official", "官方", "https://official.example", source = IdentitySource.Official)
    private fun snapshot(): UiSnapshot {
        val control = ControlProfile("official", IdentitySource.Official, profile.url, "instance", "account", "local-engine",
            true, 2000, 0, 2000, 2000, emptyList())
        return UiSnapshot(nowMillis = 1_000_000,
            account = AccountState(localDevice = LocalDevice("HEI1491", "windows"), now = 1000,
                profiles = listOf(profile), controls = mapOf(profile.id to control),
                identities = listOf(LoginIdentity(profile.id, profile.source, "官方", "alice", "account", 1, 2000)),
                servers = mapOf(profile.id to ServerSnapshot(devices = listOf(
                    RemoteDevice(profile.id, "local-engine", "HEI1491", "windows", true, false, 2000))))),
            connection = ConnectionState(info = EngineInfo("v", "p", "local-engine", "key", emptyMap())),
            tailscale = TailscaleState(loggedIn = true, selfId = "self-node", selfName = "ts-hei1491", addresses = listOf("100.64.0.1"),
                peers = listOf(TailscalePeer("other-node", "HEI1491", listOf("100.64.0.2"), true, "unknown", null, null))))
    }

    @Test fun localOfficialDeviceShowsBothSourcesWithoutMergingSameNamedPeer() {
        val snapshot = snapshot()
        val devices = snapshot.desktopDevices()
        val local = devices.single { it.local }
        assertEquals(listOf("official", "ts"), local.via)
        assertEquals("official", local.profileId)
        assertEquals("local-engine", snapshot.savedDevice(local.id)?.id)
        val remote = devices.single { !it.local }
        assertEquals(listOf("ts"), remote.via)
        assertTrue(remote.assistanceUnknown)
        assertFalse(remote.noShare)
        assertNull(snapshot.projectDevices().single { !it.local }.accepting)
        assertEquals("100.64.0.1", snapshot.tailnetAddress(local.did, local.profileId))
        assertEquals(local.via, snapshot.phoneDevices().single { it.local }.via)
    }

    @Test fun tailnetOnlyLoginAddsSelfAndLogoutRemovesItsBadge() {
        val initial = snapshot()
        val onlyTs = initial.copy(account = AccountState(localDevice = LocalDevice("HEI1491", "windows")))
        val local = onlyTs.desktopDevices().single { it.local }
        assertEquals("self-node", local.did)
        assertTrue(onlyTs.isLocalDevice(SavedDevice(local.did, local.name, local.profileId)))
        assertEquals(listOf("ts"), local.via)
        val loggedOut = initial.copy(tailscale = TailscaleState())
        assertEquals(listOf("official"), loggedOut.desktopDevices().single().via)
        assertFalse(loggedOut.isLocalDevice(SavedDevice("other-node", "HEI1491", TAILSCALE_IDENTITY)))
    }

    @Test fun localStatusSeparatesNetworkAndListening() {
        val initial = snapshot()
        assertContains(initial.localTailnetStatus(), "尚未开启")
        assertContains(initial.copy(tailnetApproval = TailnetApprovalState(listening = true)).localTailnetStatus(), "正在接收")
        assertContains(initial.copy(tailnetApproval = TailnetApprovalState(listening = true, stopping = true)).localTailnetStatus(), "正在停止")
        assertContains(initial.copy(tailscale = TailscaleState()).localTailnetStatus(), "未联网")
    }

    @Test fun oldNativeSnapshotStillParsesAndNewSnapshotPreservesSelfIdentity() {
        val raw = """{"logged_in":true,"display_name":"alice","backend_state":"Running","local_addresses":["100.64.0.1"],"peers":[]}"""
        val previous = readTailscale(parseObject(raw), TailscaleState(), 1000)
        assertNull(previous.selfId)
        val current = readTailscale(parseObject(raw.dropLast(1) + """, "self":{"id":"self-node","name":"ts-hei1491"}}"""), previous, 2000)
        assertEquals("self-node", current.selfId)
        assertEquals("ts-hei1491", current.selfName)
        assertEquals(previous.loginAt, current.loginAt)
    }
}
