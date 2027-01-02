// SPDX-License-Identifier: AGPL-3.0-only
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.desktop.*
import io.github.chenming0v0.oreach.ui.phone.DeviceMode
import io.github.chenming0v0.oreach.ui.phone.PhoneModal
import io.github.chenming0v0.oreach.ui.phone.PhoneUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class DeviceRowProjectionTest {
    private val local = RemoteDevice("official", CONTROL_LOCAL, "开发机", "windows", true, true, 2000)
    private val remote = RemoteDevice("official", CONTROL_PEER, "平板", "android", true, true, 2000)
    private val tunnel = tsTunnel()
    private val peer = tunnel.peers.single().copy(ornovaDeviceId = remote.id)

    private fun snapshot(target: RemoteDevice = remote, peers: List<TailscalePeer> = listOf(peer)): UiSnapshot {
        val base = multiAccountAssistSnapshot()
        val servers = base.account.profiles.associate { source ->
            source.id to ServerSnapshot(listOf(local.copy(profileId = source.id), target.copy(profileId = source.id)))
        }
        return base.copy(tailscale = tunnel.copy(peers = peers),
            connection = base.connection.copy(info = requireNotNull(base.connection.info).copy(deviceId = local.id)),
            account = base.account.copy(localDevice = LocalDevice(local.name, local.platform), servers = servers,
                controls = base.account.controls.mapValues { it.value.copy(deviceId = local.id) }))
    }

    @Test fun threeSourcesShareOneRowAndBothFiltersKeepTheOriginalTarget() = runTest {
        val value = snapshot()
        val remoteRecords = value.projectDevices().filterNot { it.local }
        val keys = remoteRecords.map { it.key }.toSet()
        assertEquals(3, keys.size)
        val primary = remoteRecords.single { it.sourceKey == "official" }
        val labels = listOf("official", "server:home", "ts")
        val desktop = DesktopModel(this).apply { applySnapshot(value) }
        val phone = PhoneUiState(this).apply { applySnapshot(value) }
        val pcRow = desktop.devices.single { !it.local }
        val mobileRow = phone.devices.single { !it.local }
        assertEquals(labels, pcRow.via)
        assertEquals(labels, mobileRow.via)
        assertEquals(keys, pcRow.memberKeys)
        assertEquals(keys, mobileRow.memberKeys)
        assertEquals(primary.device, desktop.savedDevice(pcRow.id))
        assertEquals(primary.device, phone.resolveDevice(mobileRow.id))
        assertTrue(pcRow.canRequestControl && mobileRow.canRequestControl)
        for (key in listOf("all", "official", "server", "ts")) {
            phone.filter = key
            assertEquals(mobileRow, phone.visibleDevices().filter(phone::matchFilter).single { !it.local })
        }
        phone.filter = "all"
        for (query in listOf(remote.name, remote.id, peer.name, peer.id, "官方", "家庭服务器", "TS")) {
            assertEquals(pcRow, desktop.searchDevices(query).single { !it.local })
            assertEquals(mobileRow, phone.searchDevices(query).single { !it.local })
        }
        assertTrue(desktop.searchDevices("完全不匹配").isEmpty())
        assertTrue(phone.searchDevices("完全不匹配").isEmpty())
        for (record in remoteRecords) assertEquals(record.device, value.savedDevice(record.key))
        val unlinked = snapshot(peers = listOf(peer.copy(ornovaDeviceId = null)))
        phone.applySnapshot(unlinked)
        phone.filter = "ts"
        assertEquals(peer.id, phone.visibleDevices().filter(phone::matchFilter).single { !it.local }.did)
        phone.filter = "server"
        assertEquals(remote.id, phone.visibleDevices().filter(phone::matchFilter).single { !it.local }.did)
    }

    @Test fun cachedBindingKeepsLabelsDuringReconnectWithoutGrantingControl() {
        val offline = remote.copy(online = false, acceptingSessions = false, leaseExpiresAt = 900)
        val value = snapshot(offline)
        val active = value.deviceRows().single { !it.local }
        assertEquals(TAILSCALE_IDENTITY, active.device.profileId)
        assertEquals(peer.id, active.device.id)
        assertEquals(remote.name, active.displayName)
        assertEquals(remote.platform, active.platform)
        assertTrue(value.phoneDevices().single { !it.local }.canRequestControl)
        val reconnecting = value.copy(tailscale = value.tailscale.copy(reconnecting = true))
        val row = reconnecting.deviceRows().single { !it.local }
        assertEquals(active.sourceKeys, row.sourceKeys)
        assertEquals(active.memberKeys, row.memberKeys)
        assertFalse(row.online)
        assertFalse(reconnecting.phoneDevices().single { !it.local }.canRequestControl)
        assertFalse(reconnecting.desktopDevices().single { !it.local }.canRequestControl)
        val loggedOut = value.copy(tailscale = TailscaleState(initialized = true))
        assertEquals(listOf("official", "server:home"), loggedOut.deviceRows().single { !it.local }.sourceKeys)
    }

    @Test fun restoringOfficialPresenceDoesNotChangeAnActiveTailnetSession() = runTest {
        val auth = MediaAuthorization("ts-route", "", "session", peer.id, "", MediaRole.Client, 1u, 2000,
            source = MediaAuthorizationSource.Tailscale)
        val media = MediaUiState(authorization = auth, phase = MediaPhase.Streaming, firstFrame = true)
        val desktop = DesktopModel()
        val phone = PhoneUiState(this)
        val sessionKey = SavedDevice(peer.id, peer.name, TAILSCALE_IDENTITY).trustKey
        for (online in listOf(false, true)) {
            val value = snapshot(remote.copy(online = online, acceptingSessions = online)).copy(media = media)
            desktop.applySnapshot(value)
            phone.applySnapshot(value)
            val row = desktop.devices.single { !it.local }
            assertEquals(if (online) remote.profileId else TAILSCALE_IDENTITY, row.profileId)
            assertEquals(sessionKey, desktop.session?.deviceId)
            assertEquals(sessionKey, phone.session?.deviceId)
            assertEquals(remote.name, desktop.session?.name)
            assertEquals(remote.name, phone.session?.name)
            assertTrue(desktop.isMineControlled(row))
            assertTrue(phone.devices.single { !it.local }.showsSession(phone.session))
        }
    }

    @Test fun remoteListsExcludeLocalAliasesButKeepSameNamedTsDeviceAndRealIdentity() = runTest {
        val tsId = "remote-ts-id"
        val namesake = peer.copy(
            id = tsId,
            name = "oreach-开发机-mofo-12.example.ts.net",
            ornovaDeviceId = null,
        )
        val value = snapshot(peers = listOf(peer, namesake))
        val desktop = DesktopModel(this).apply { applySnapshot(value) }
        val phone = PhoneUiState(this).apply { applySnapshot(value) }
        val localRow = value.deviceRows().single { it.local }
        val remoteTs = value.deviceRows().single { it.device.id == tsId }

        assertTrue(localRow.sourceKeys.containsAll(listOf("official", "server:home", "ts")))
        assertEquals("开发机", remoteTs.displayName)
        assertEquals(tsId, remoteTs.device.id)
        assertEquals(TAILSCALE_IDENTITY, remoteTs.device.profileId)
        assertTrue(desktop.devices.any { it.local })
        assertTrue(phone.devices.any { it.local })
        assertTrue(desktop.visibleDevices().none { it.local })
        assertTrue(phone.visibleDevices().none { it.local })
        assertTrue(desktop.searchDevices("开发机").none { it.local })
        assertTrue(phone.searchDevices("开发机").none { it.local })
        assertEquals(tsId, desktop.searchDevices("开发机").single().did)
        assertEquals(tsId, phone.searchDevices("开发机").single().did)
    }

    @Test fun localOnlySnapshotHasNoRemoteListOrSearchRows() = runTest {
        val value = snapshot(peers = emptyList()).let { snapshot ->
            snapshot.copy(account = snapshot.account.copy(servers = snapshot.account.servers.mapValues { (_, server) ->
                server.copy(devices = server.devices.filter { it.id == local.id })
            }))
        }
        val desktop = DesktopModel(this).apply { applySnapshot(value) }
        val phone = PhoneUiState(this).apply { applySnapshot(value) }

        assertTrue(value.deviceRows().single().local)
        assertEquals(1, desktop.devices.count { it.local })
        assertEquals(1, phone.devices.count { it.local })
        assertTrue(desktop.visibleDevices().isEmpty())
        assertTrue(phone.visibleDevices().isEmpty())
        assertTrue(desktop.searchDevices("开发机").isEmpty())
        assertTrue(phone.searchDevices("开发机").isEmpty())
    }

    @Test fun namesAndUnverifiedOrAmbiguousNodesCannotLinkIdentities() {
        val phone = remote.copy(name = "Model-X")
        val namesake = peer.copy(name = "oreach-Model-X-mofo")
        for (nodes in listOf(
            listOf(namesake.copy(ornovaDeviceId = null)),
            listOf(namesake.copy(ornovaDeviceId = null, id = phone.id)),
            listOf(namesake.copy(ornovaDeviceId = "2".repeat(63))),
            listOf(namesake.copy(sameAccount = false)),
            listOf(namesake.copy(sameAccount = null)),
            listOf(namesake.copy(addresses = emptyList())),
            listOf(namesake, namesake.copy(id = "other-node", addresses = listOf("100.64.0.9"))),
        )) {
            val rows = snapshot(phone, nodes).deviceRows().filterNot { it.local }
            assertEquals(1 + nodes.size, rows.size)
            val account = rows.single { it.sourceKey == "official" }
            assertEquals(phone.id, account.device.id)
            assertEquals(listOf("official", "server:home"), account.sourceKeys)
            assertEquals(nodes.size, rows.count { it.sourceKeys == listOf("ts") })
        }
    }

    @Test fun offlineNamesakeIsAlwaysAnotherDeviceEvenAfterItComesOnline() {
        for (online in listOf(false, true)) {
            val other = local.copy(id = remote.id, online = online, acceptingSessions = online, leaseExpiresAt = if (online) 2000 else 900)
            val value = snapshot(other, emptyList())
            val row = value.deviceRows().single { !it.local }
            assertEquals(local.name, row.displayName)
            assertEquals(other.id, row.device.id)
            assertFalse(value.isLocalDevice(row.device))
            assertEquals(online, value.phoneDevices().single { !it.local }.canRequestControl)
            assertEquals(online, value.desktopDevices().single { !it.local }.canRequestControl)
        }
    }

    @Test fun localAliasesNeverOpenDetailsButBothClientsCanDiscoverTheRemote() = runTest {
        val value = snapshot()
        val calls = mutableListOf<UiAction>()
        val actions = object : UiActions {
            override val state = MutableStateFlow(value)
            override suspend fun dispatch(action: UiAction): UiResult {
                calls += action
                return UiResult.Accepted()
            }
        }
        val desktop = DesktopModel(this, actions).apply { view = DesktopView.All; applySnapshot(value) }
        val phone = PhoneUiState(this, actions).apply { applySnapshot(value) }
        val self = value.deviceRows().single { it.local }
        val localKeys = value.projectDevices().filter { it.local }.map { it.key }.toSet() +
            SavedDevice(requireNotNull(tunnel.selfId), "旧别名", TAILSCALE_IDENTITY).trustKey
        assertEquals(localKeys, self.memberKeys)
        assertEquals(listOf("official", "server:home", "ts"), self.sourceKeys)
        val desktopSelf = desktop.devices.single { it.local }
        assertFalse(desktopSelf.canRequestControl)
        assertNull(desktop.controlTarget(desktopSelf))
        assertFalse(phone.devices.single { it.local }.canRequestControl)
        for (key in localKeys) {
            desktop.openDevice(key)
            phone.openDevice(key)
            assertNull(phone.resolveDevice(key))
        }
        runCurrent()
        assertEquals(DesktopView.All, desktop.view)
        assertNull(phone.detailId)
        assertTrue(calls.isEmpty())
        val target = value.deviceRows().single { !it.local }
        desktop.openDevice(target.key)
        phone.openDevice(target.key)
        runCurrent()
        assertEquals(DesktopView.Device(target.key), desktop.view)
        assertEquals(target.key, phone.currentDetail()?.id)
        assertEquals(target.device, desktop.controlTarget(desktop.devices.single { !it.local }))
        assertEquals(listOf<UiAction>(UiAction.Discover(target.device), UiAction.Discover(target.device)), calls)
    }

    @Test fun lateSelfIdentificationClosesBothDetailsAndBlocksStaleClicksAndPendingMounts() = runTest {
        val before = snapshot(peers = listOf(peer.copy(ornovaDeviceId = null)))
        val oldDesktop = before.desktopDevices().single { it.profileId == TAILSCALE_IDENTITY }
        val oldPhone = before.phoneDevices().single { it.profileId == TAILSCALE_IDENTITY }
        val target = requireNotNull(before.savedDevice(oldDesktop.id))
        val desktop = DesktopModel().apply { applySnapshot(before); openDevice(oldDesktop.id, oldDesktop) }
        val phone = PhoneUiState(this).apply { applySnapshot(before); openDevice(oldPhone.id, oldPhone) }
        runCurrent()
        assertEquals(DesktopView.Device(oldDesktop.id), desktop.view)
        assertEquals(oldPhone.id, phone.detailId)
        val route = ConnectionRoute("cached", "上次线路", RouteSource.Tailscale, "derp", true, "可用",
            targetDeviceId = target.id, expiresAt = before.nowMillis + 30_000, grant = SessionPurpose.RemoteControl.wire)
        val link = before.connection.copy(selectedDevice = target, routeTarget = target.id, routes = RouteSelection(listOf(route)))
        val routed = before.copy(connection = link)
        assertTrue(routed.projectLines().single().usable)
        val progress = PhoneModal.Connect(target.name, target.trustKey, null, DeviceMode.Control,
            phone.routeForLine(routed.phoneLines().single()), route.id, natHard = false, target = target)
        phone.push(progress)
        assertSame(progress, phone.top())
        val after = snapshot(peers = listOf(peer.copy(ornovaDeviceId = local.id))).copy(connection = link,
            pendingConnection = UiPendingConnection(target, UiSessionMode.Control, before.nowMillis))
        assertTrue(after.isLocalDevice(target))
        assertNull(after.remotePendingConnection)
        desktop.applySnapshot(after)
        phone.applySnapshot(after)
        desktop.openDevice(oldDesktop.id, oldDesktop)
        phone.openDevice(oldPhone.id, oldPhone)
        assertEquals(DesktopView.All, desktop.view)
        assertNull(phone.detailId)
        assertNull(phone.resolveDevice(target.trustKey))
        assertNull(phone.top())
        phone.push(progress)
        assertNull(phone.top())
        assertFalse(after.projectLines().single().usable)
        assertFalse(desktop.lines().single().ok)
        assertFalse(phone.lines().single().ok)
        assertNull(desktop.session)
        assertNull(phone.session)
    }

    @Test fun unmergedOfflineTailnetGhostIsHiddenWhileOnlineAndMergedOfflineRemainVisible() {
        val unmergedOffline = peer.copy(id = "ghost-offline", name = "oreach-ghost-mofo", online = false, ornovaDeviceId = null)
        val unmergedOnline = peer.copy(id = "ghost-online", name = "oreach-online-mofo", online = true, ornovaDeviceId = null)
        val mergedOffline = peer.copy(id = "merged-offline", name = "oreach-merged-mofo", online = false, ornovaDeviceId = remote.id)
        val value = snapshot(
            target = remote.copy(online = false, acceptingSessions = false, leaseExpiresAt = 900),
            peers = listOf(unmergedOffline, unmergedOnline, mergedOffline),
        )
        val rows = value.deviceRows().filterNot { it.local }
        assertTrue(rows.none { it.device.id == unmergedOffline.id })
        assertTrue(rows.any { it.device.id == unmergedOnline.id && it.sourceKeys == listOf("ts") })
        val merged = rows.single { it.device.id == remote.id }
        assertTrue("ts" in merged.sourceKeys)
        // Active session keeps an otherwise unmerged offline TS peer visible.
        val activeGhost = value.copy(connection = value.connection.copy(peerDeviceId = unmergedOffline.id))
        assertTrue(activeGhost.deviceRows().any { it.device.id == unmergedOffline.id })
    }
}
