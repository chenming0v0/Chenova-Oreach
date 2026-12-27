// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.SecretStore
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.desktop.*
import io.github.chenming0v0.oreach.ui.phone.PhoneUiState
import io.github.chenming0v0.oreach.ui.phone.DeviceMode
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class UiContractTest {
    @Test fun displayOrderIsStableAcrossSourcesWithoutChangingDeviceIdentity() {
        val home = ServerProfile("home", "家庭", "https://home.example")
        val official = ServerProfile("official", "官方", "https://official.example", source = IdentitySource.Official)
        val profiles = listOf(home, official)
        val account = AccountState(profiles = profiles, now = 1000,
            identities = profiles.map { LoginIdentity(it.id, it.source, it.name, "alice", "account", 10, 2000) },
            servers = profiles.associate { profile -> profile.id to ServerSnapshot(devices = listOf(
                RemoteDevice(profile.id, "same", profile.name, "windows", true, true, 2000),
                RemoteDevice(profile.id, "second", profile.name + "离线", "android", false, false, 900))) })
        val value = UiSnapshot(account = account, nowMillis = 1_000_000,
            tailscale = TailscaleState(loggedIn = true, peers = listOf(
                TailscalePeer("same", "Tailnet", emptyList(), true, "derp", null, null))))
        val original = value.projectDevices()
        val expected = listOf("official", "official", "home", "home", TAILSCALE_IDENTITY)
        assertEquals(expected, value.phoneDevices().map { it.profileId })
        assertEquals(expected, value.desktopDevices().map { it.profileId })
        assertEquals(listOf("same", "second", "same", "second", "same"), value.phoneDevices().map { it.did })
        assertEquals(original.map { it.key }.toSet(), value.phoneDevices().map { it.id }.toSet())
        assertEquals(original, value.projectDevices())
        value.phoneDevices().forEach { assertEquals(it.profileId, value.savedDevice(it.id)?.profileId) }
        val expired = value.copy(account = account.copy(identities = account.identities.filter { it.id != official.id }))
        assertEquals(listOf("home", "home", TAILSCALE_IDENTITY), expired.desktopDevices().map { it.profileId })
    }

    @Test fun freshModelsContainNoInventedAccountDeviceOrRoute() = runTest {
        val phone = PhoneUiState(this)
        val desktop = DesktopModel(this)
        assertFalse(phone.officialLoggedIn)
        assertFalse(desktop.tsLoggedIn)
        assertTrue(phone.devices.isEmpty())
        assertTrue(desktop.lines().isEmpty())
        assertTrue(phone.host.id.isEmpty())
        assertTrue(desktop.host.code.isEmpty())
        phone.officialLoggedIn = true
        desktop.tsLoggedIn = true
        assertFalse(phone.officialLoggedIn)
        assertFalse(desktop.tsLoggedIn)
    }

    @Test fun sameDeviceIdInTwoProfilesRetainsDistinctIdentityAndRouteIds() {
        val a = ServerProfile("a", "甲", "https://a.example")
        val b = ServerProfile("b", "乙", "https://b.example")
        val account = AccountState(profiles = listOf(a, b), now = 1000, identities = listOf(
            LoginIdentity("a", IdentitySource.SelfHosted, "甲", "alice", "account-a", 10, 2000),
            LoginIdentity("b", IdentitySource.SelfHosted, "乙", "bob", "account-b", 20, 2000)), servers = listOf(a, b).associate {
                it.id to ServerSnapshot(devices = listOf(RemoteDevice(it.id, "same", it.name, "windows", true, true, 2000)))
            })
        val route = ConnectionRoute("opaque:engine/route?01", "甲", RouteSource.SelfHosted, "direct-quic", true, "可用",
            "a", "same", expiresAt = 1_030_000, grant = SessionPurpose.RemoteControl.wire)
        val value = UiSnapshot(account = account, connection = ConnectionState(routes = RouteSelection(listOf(route)), routeTarget = "same"), nowMillis = 1_000_000)
        assertEquals(2, value.projectDevices().map { it.key }.distinct().size)
        assertEquals(route.id, value.phoneLines().single().id)
        assertEquals(route.id, value.desktopLines().single().id)
        assertTrue(value.projectLines().single().usable)
        assertEquals("b", value.orderedIdentities().first().id)
        assertEquals("a", value.savedDevice(value.projectDevices().first().key)?.profileId)
    }

    @Test fun routeCardReadsTheRawRelayPathAndKeepsUnknownTransportUnconfirmed() {
        val relay = ConnectionRoute("candidate-a", "自建服务器", RouteSource.SelfHosted, "relay-quic", true, "可连接")
        val unknown = relay.copy(id = "candidate-b", path = "unknown")
        val state = UiSnapshot(connection = ConnectionState(routes = RouteSelection(listOf(relay, unknown))))
        assertEquals("中继 · 端到端加密", state.routeSummaryFor(relay.id, "server:home"))
        assertEquals("连接路径待确认", state.routeSummaryFor(unknown.id, "server:home"))
    }

    @Test fun serverLatencyIsLabeledAndExpiredOrOtherDeviceSamplesAreNotReused() {
        val sample = LatencySample(LatencyTarget.Server, "https://a.example", 1_000_000, 12.4)
        val route = ConnectionRoute("actual", "服务", RouteSource.SelfHosted, "direct-quic", true, "可连接 · 30 秒内有效", "a", "peer", sample,
            1_030_000, SessionPurpose.RemoteControl.wire)
        val state = UiSnapshot(connection = ConnectionState(routeTarget = "peer", routes = RouteSelection(listOf(route))), nowMillis = 1_001_000)
        assertTrue(state.projectLines().single().latencyLabel.contains("HTTPS"))
        assertEquals(12, state.projectLines().single().milliseconds)
        assertEquals("点对点直连 · 可连接 · 30 秒内有效", state.phoneLines().single().sub)
        assertEquals(state.phoneLines().single().sub, state.desktopLines().single().sub)
        val atExpiry = state.copy(nowMillis = 1_030_000)
        assertNull(atExpiry.projectLines().single().milliseconds)
        assertFalse(atExpiry.projectLines().single().usable)
        assertEquals("已过期", atExpiry.projectLines().single().latencyLabel)
        assertEquals("点对点直连", atExpiry.phoneLines().single().sub)
        assertEquals(atExpiry.phoneLines().single().sub, atExpiry.desktopLines().single().sub)
        val wrong = route.copy(latency = sample.copy(target = LatencyTarget.Device, targetId = "previous-peer"))
        assertNull(state.copy(connection = state.connection.copy(routes = RouteSelection(listOf(wrong)))).projectLines().single().milliseconds)
        val timeout = route.copy(available = false, expiresAt = null, unavailableCode = "timeout")
        val unavailable = state.copy(connection = state.connection.copy(routes = RouteSelection(listOf(timeout)))).projectLines().single()
        assertFalse(unavailable.usable)
        assertNull(unavailable.milliseconds)
        assertEquals("超时", unavailable.latencyLabel)
    }

    @Test fun viewModeKeepsRealFirstFrameButBlocksNativeInputAndPhoneRetainsMode() = runTest {
        val auth = MediaAuthorization("route", "profile", "session", "peer", "key", MediaRole.Client, 1u, 2000)
        val media = MediaUiState(authorization = auth, phase = MediaPhase.Streaming, firstFrame = true, viewOnly = true,
            platform = MediaPlatformState(inputAvailable = true, inputEnabled = false))
        val value = UiSnapshot(media = media, mode = UiSessionMode.View, nowMillis = 1_000_000)
        assertTrue(value.streaming)
        assertFalse(value.inputAllowed)
        assertFalse(media.canControl)
        val phone = PhoneUiState(this)
        phone.applySnapshot(value)
        assertEquals(DeviceMode.View, phone.session?.mode)
        assertEquals("session", phone.session?.sessionId)
    }

    @Test fun desktopFormEditsParticipateInComposeSnapshots() {
        val form = AddServerModal()
        val writes = mutableSetOf<Any>()
        Snapshot.observe(readObserver = null, writeObserver = { writes += it }) {
            form.url = "https://real.example"
            form.step = 2
            form.err = "请核对指纹"
        }
        assertEquals(3, writes.size)
        assertEquals(2, form.step)
        assertEquals("请核对指纹", form.err)
    }

    @Test fun ticksCannotCreateAConnectedSessionAndSwitchingDoesNotRewriteActiveRoute() = runTest {
        val desktop = DesktopModel(this)
        val modal = ConnectModal(ConnectTarget("peer"), "route", "control", PathInfo("route", "", "", emptyList(), false, ""))
        repeat(10) { desktop.tickConnect(modal) }
        assertFalse(modal.done)
        assertEquals(0, modal.stage)
        desktop.openSession(modal)
        assertNull(desktop.session)
    }

    @Test fun loginUsesExistingStoreAndPasswordRemainsInProfileSecretStorage() = runTest {
        val secrets = MemorySecrets()
        val engine = ControlFixture()
        val runtime = UiRuntime(engine, secrets, this, localDevice = LocalDevice("测试电脑", "windows"), clock = { 1_000_000 })
        try {
            assertIs<UiResult.Completed>(runtime.dispatch(UiAction.SaveProfile("家里", "https://home.example")))
            val profile = runtime.state.value.account.selected!!
            assertFalse(runtime.state.value.account.identities.any { it.validAt(1000) })
            assertIs<UiResult.Completed>(runtime.dispatch(UiAction.Login(profile.id, "alice", "profile-secret")))
            assertTrue(engine.calls.any { it.first == "backend" && it.second.text("path") == "/v0/auth/login" })
            assertEquals("profile-secret", secrets.values[profile.passwordKey])
            assertFalse(runtime.state.value.toString().contains("profile-secret"))
            assertIs<UiResult.Unavailable>(runtime.dispatch(UiAction.Unsupported("文件传输")))
            runtime.sessionMode = UiSessionMode.View
            assertIs<UiResult.Unavailable>(runtime.dispatch(UiAction.SetInputEnabled(true)))
        } finally { runtime.dispose() }
    }

    @Test fun statsOpacityRestoresZeroAcrossRuntimes() = runTest {
        val secrets = MemorySecrets()
        val first = UiRuntime(ControlFixture(), secrets, this)
        try {
            assertNull(first.loadStatsOpacity())
            first.saveStatsOpacity(0)
        } finally { first.dispose() }
        val reopened = UiRuntime(ControlFixture(), secrets, this)
        try { assertEquals(0, reopened.loadStatsOpacity()) } finally { reopened.dispose() }
    }

    private class MemorySecrets : SecretStore {
        val values = mutableMapOf<String, String>()
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String) { values[key] = value }
        override fun delete(key: String) { values.remove(key) }
    }
}
