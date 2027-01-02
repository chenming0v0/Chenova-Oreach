// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.phone.DeviceOs
import kotlinx.coroutines.test.runTest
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
            tailscale = TailscaleState(loggedIn = true, selfId = "self-node", selfName = "ts-hei1491-mofo", addresses = listOf("100.64.0.1"),
                peers = listOf(TailscalePeer("other-node", "HEI1491", listOf("100.64.0.2"), true, "unknown", null, null, sameAccount = true))))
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
        assertFalse(remote.assistanceUnknown)
        assertTrue(remote.online)
        assertEquals(true, snapshot.projectDevices().single { !it.local }.accepting)
        assertEquals("100.64.0.1", snapshot.tailnetAddress(local.did, local.profileId))
        assertEquals(local.via, snapshot.phoneDevices().single { it.local }.via)
    }

    @Test fun onlyMatchingLiveControlCanCorrectStaleLocalLease() {
        val initial = snapshot().copy(tailscale = TailscaleState())
        val control = initial.account.controls.getValue(profile.id)
        val cached = initial.account.devices.single().copy(online = false, leaseExpiresAt = 0)
        fun withControl(value: ControlProfile) = initial.copy(account = initial.account.copy(
            controls = mapOf(profile.id to value), servers = mapOf(profile.id to ServerSnapshot(listOf(cached)))))
        val local = withControl(control).projectDevices().single()
        assertTrue(local.local && local.online)
        assertEquals(false, local.accepting)
        assertEquals(control.accountId, local.device.ownerAccount)
        assertEquals(control.instanceId, local.device.ownerInstance)
        assertFalse(withControl(control.copy(leaseExpiresAt = 1000)).projectDevices().single().online)
        for (stale in listOf(control.copy(accountId = "old-account"), control.copy(source = IdentitySource.SelfHosted))) {
            val snapshot = withControl(stale)
            assertNull(snapshot.hostProfile())
            assertFalse(snapshot.projectDevices().single().online)
            assertNull(snapshot.projectDevices().single().device.ownerInstance)
        }
    }

    @Test fun anotherRegisteredSourceIdentifiesThisEngineBeforeInfoLoads() {
        val initial = snapshot()
        val other = initial.account.controls.getValue(profile.id).copy(profileId = "home", source = IdentitySource.SelfHosted)
        val snapshot = initial.copy(connection = ConnectionState(), tailscale = TailscaleState(),
            account = initial.account.copy(controls = mapOf("home" to other)))
        assertTrue(snapshot.projectDevices().single().local)
        assertFalse(snapshot.isLocalDevice(SavedDevice(other.deviceId, "HEI1491", TAILSCALE_IDENTITY)))
    }

    @Test fun unscopedTargetsCheckBothIdentityDomainsWithoutConfusingScopedIds() {
        val value = snapshot()
        val engine = requireNotNull(value.connection.info).deviceId
        val node = requireNotNull(value.tailscale.selfId)
        assertTrue(value.isLocalDevice(SavedDevice(engine, "旧名称")))
        assertTrue(value.isLocalDevice(SavedDevice(node, "旧名称")))
        assertFalse(value.isLocalDevice(SavedDevice(engine, "同号节点", TAILSCALE_IDENTITY)))
        assertFalse(value.isLocalDevice(SavedDevice(node, "同号设备", profile.id)))
    }

    @Test fun localAddressAndAmbiguousNodeIdsNeverOfferTailnetControl() {
        val initial = snapshot()
        val peer = initial.tailscale.peers.single()
        val alias = peer.copy(id = "alias", addresses = initial.tailscale.addresses)
        val snapshot = initial.copy(tailscale = initial.tailscale.copy(peers = listOf(alias, peer, peer.copy(name = "duplicate"))))
        assertTrue(snapshot.isLocalDevice(SavedDevice(alias.id, alias.name, TAILSCALE_IDENTITY)))
        assertTrue(snapshot.projectDevices().single().local)
    }

    @Test fun tailnetSameAccountPeerProjectsOsCleanNameAndAccepting() {
        val initial = snapshot()
        for (membership in listOf(true, false, null)) {
            val peer = initial.tailscale.peers.single().copy(
                name = "oreach-HEI1491-mofo",
                os = "windows",
                sameAccount = membership,
            )
            val snapshot = initial.copy(tailscale = initial.tailscale.copy(peers = listOf(peer)))
            val phone = snapshot.phoneDevices().single { !it.local }
            val desktop = snapshot.desktopDevices().single { !it.local }
            assertTrue(phone.online && desktop.online)
            assertEquals("HEI1491", phone.name)
            assertEquals("HEI1491", desktop.name)
            assertEquals(DeviceOs.Windows, phone.os)
            assertEquals("win", desktop.os)
            assertEquals(membership == true, phone.canRequestControl)
            assertFalse(desktop.assistanceUnknown)
            assertEquals(membership == true, desktop.accepting)
        }
    }

    @Test fun incompleteTailnetIdentityCannotRequestControl() {
        val initial = snapshot()
        val node = initial.tailscale
        for (incomplete in listOf(node.copy(selfId = null), node.copy(addresses = emptyList()),
            node.copy(peers = listOf(node.peers.single().copy(addresses = emptyList()))))) {
            val snapshot = initial.copy(tailscale = incomplete)
            assertFalse(snapshot.phoneDevices().single { !it.local }.canRequestControl)
            assertEquals(false, snapshot.desktopDevices().single { !it.local }.accepting)
        }
    }

    @Test fun tailnetOnlyLocalNameCleansDisplayWithoutChangingRawSelfIdentity() {
        val base = snapshot().copy(account = AccountState())
        val names = listOf(
            "my-host.example.ts.net." to "my-host",
            "my-host-mofo" to "my-host",
            "oreach-HEI1491-mofo-12." to "HEI1491",
            "OREACH-Hei1491-MoFo-12.EXAMPLE.TS.NET." to "Hei1491",
        )
        for ((rawName, expected) in names) {
            val value = base.copy(tailscale = base.tailscale.copy(selfId = "self-node", selfName = rawName, peers = emptyList()))
            val desktop = value.desktopDevices().single()
            val phone = value.phoneDevices().single()
            assertTrue(desktop.local && phone.local)
            assertEquals(expected, desktop.name)
            assertEquals(expected, phone.name)
            assertEquals("self-node", value.tailscale.selfId)
            assertEquals(rawName, value.tailscale.selfName)
        }
    }

    @Test fun lateTailnetSelfIdentityHidesSelfButKeepsSameNamedRemoteOnBothClients() = runTest {
        val rawName = "oreach-HEI1491-mofo-12.example.ts.net."
        val remoteId = "same-name-remote"
        val before = snapshot().copy(
            account = AccountState(),
            tailscale = snapshot().tailscale.copy(selfId = null, selfName = rawName, peers = listOf(
                TailscalePeer("late-self", rawName, listOf("100.64.0.2"), true, path = "unknown", latency = null, targetIp = null, sameAccount = true, os = "windows"),
                TailscalePeer(remoteId, rawName, listOf("100.64.0.3"), true, path = "unknown", latency = null, targetIp = null, sameAccount = true, os = "windows"),
            )),
        )
        val after = before.copy(tailscale = before.tailscale.copy(selfId = "late-self"))
        val desktop = io.github.chenming0v0.oreach.ui.desktop.DesktopModel(this).apply { applySnapshot(before) }
        val phone = io.github.chenming0v0.oreach.ui.phone.PhoneUiState(this).apply { applySnapshot(before) }
        assertEquals(setOf("late-self", remoteId), desktop.visibleDevices().map { it.did }.toSet())
        assertEquals(setOf("late-self", remoteId), phone.visibleDevices().map { it.did }.toSet())
        desktop.applySnapshot(after)
        phone.applySnapshot(after)

        assertEquals("late-self", after.tailscale.selfId)
        assertEquals(rawName, after.tailscale.selfName)
        assertEquals("HEI1491", desktop.devices.single { it.local }.name)
        assertEquals("HEI1491", phone.devices.single { it.local }.name)
        assertEquals(listOf(remoteId), desktop.visibleDevices().map { it.did })
        assertEquals(listOf(remoteId), phone.visibleDevices().map { it.did })
        assertEquals("HEI1491", desktop.visibleDevices().single().name)
        assertEquals("HEI1491", phone.visibleDevices().single().name)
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
        assertContains(initial.localTailnetStatus(), "正在准备远控")
        val ready = initial.copy(tailnetHost = TailnetHostState(listening = true),
            media = MediaUiState(platform = MediaPlatformState(hostAvailable = true)))
        assertContains(ready.localTailnetStatus(), "同账号可远控")
        assertContains(initial.copy(tailscale = TailscaleState()).localTailnetStatus(), "未联网")
    }

    @Test fun oldNativeSnapshotStillParsesAndNewSnapshotPreservesSelfIdentity() {
        val raw = """{"logged_in":true,"display_name":"alice","backend_state":"Running","local_addresses":["100.64.0.1"],"peers":[]}"""
        val previous = readTailscale(parseObject(raw), TailscaleState(), 1000)
        assertNull(previous.selfId)
        val oldSnapshot = snapshot().copy(tailscale = previous, account = AccountState())
        assertTrue(oldSnapshot.projectDevices().isEmpty())
        assertFalse(oldSnapshot.isLocalDevice(SavedDevice("local-engine", "HEI1491", TAILSCALE_IDENTITY)))
        val current = readTailscale(parseObject(raw.dropLast(1) + """, "self":{"id":"self-node","name":"ts-hei1491-mofo"}}"""), previous, 2000)
        assertEquals("self-node", current.selfId)
        assertEquals("ts-hei1491-mofo", current.selfName)
        assertEquals(previous.loginAt, current.loginAt)
    }
}
