// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.remotemount

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.phone.phoneConnectError
import io.github.chenming0v0.oreach.ui.session.*
import kotlin.test.*

class RemoteMountProjectionTest {
    private val auth = MediaAuthorization("current", "profile", "session", "peer", "public", MediaRole.Client, 7u, Long.MAX_VALUE)
    private val ready = UiSnapshot(media = MediaUiState(authorization = auth, target = MediaTarget(10u, 7u),
        phase = MediaPhase.Streaming, firstFrame = true, platform = MediaPlatformState(inputAvailable = true, inputEnabled = true)), nowMillis = 10_000)
    private val pending = UiPendingConnection(SavedDevice("peer", "手机", "profile"), UiSessionMode.Control, 1L, submitted = true)

    @Test fun alreadyAuthorizedClientLosesPresentationAndInputWhenItsIdentityIsLocal() {
        assertTrue(ready.liveClient && ready.streaming && ready.inputAllowed)
        val account = ready.copy(connection = ConnectionState(info = EngineInfo("v", "p", auth.peerDeviceId, "key", emptyMap())))
        val tunnel = tsTunnel()
        val tailnet = ready.copy(tailscale = tunnel, media = ready.media.copy(authorization = auth.copy(
            source = MediaAuthorizationSource.Tailscale, profileId = "", peerDeviceId = requireNotNull(tunnel.selfId))))
        for (value in listOf(account, tailnet)) {
            assertTrue(value.media.canControl)
            assertFalse(value.liveClient)
            assertFalse(value.streaming)
            assertFalse(value.inputAllowed)
        }
    }

    @Test fun platformFollowsExactAccountTargetAcrossAuthorization() {
        val phone = RemoteDevice("profile", "peer", "手机", "android", true, true, Long.MAX_VALUE)
        val other = phone.copy(profileId = "other", name = "同号电脑", platform = "windows")
        val account = AccountState(
            identities = listOf("other", "profile").map { LoginIdentity(it, IdentitySource.SelfHosted, it, "user", "account", 1L) },
            servers = mapOf("other" to ServerSnapshot(listOf(other)), "profile" to ServerSnapshot(listOf(phone))))
        val opening = UiSnapshot(account = account, pendingConnection = pending)
        assertEquals("android", opening.pendingRemoteInfo().targetPlatform)
        assertEquals("android", ready.copy(account = account).remoteInfo().targetPlatform)
        assertEquals("手机", ready.copy(account = account).remoteInfo().name)
        val node = pending.copy(device = pending.device.copy(profileId = TAILSCALE_IDENTITY))
        assertEquals("unknown", opening.copy(pendingConnection = node).pendingRemoteInfo().targetPlatform)
        assertEquals("unknown", ready.copy(account = account, media = ready.media.copy(
            authorization = auth.copy(source = MediaAuthorizationSource.Tailscale))).remoteInfo().targetPlatform)
    }

    @Test fun verifiedTailnetMountSharesTheCardNameAndPlatformButOnlyShowsItsOwnRoutes() {
        val base = multiAccountAssistSnapshot()
        val card = RemoteDevice("official", CONTROL_PEER, "客厅平板", "android", true, true, 2000)
        val ts = tsTunnel()
        val peer = ts.peers.single().copy(ornovaDeviceId = card.id)
        val device = SavedDevice(peer.id, peer.name, TAILSCALE_IDENTITY)
        val route = ConnectionRoute(auth.routeId, "组网线路", RouteSource.Tailscale, "derp", true, "可用",
            targetDeviceId = peer.id, grant = SessionPurpose.RemoteControl.wire)
        val other = route.copy(id = "other", name = "同号账号线路", source = RouteSource.Official, profileId = card.profileId)
        val snapshot = base.copy(tailscale = ts.copy(peers = listOf(peer)),
            account = base.account.copy(servers = mapOf(card.profileId to ServerSnapshot(listOf(card)))),
            connection = base.connection.copy(routes = RouteSelection(listOf(route, other), other.id), selectedDevice = device))
        val opening = snapshot.copy(pendingConnection = pending.copy(device = device)).pendingRemoteInfo()
        val active = snapshot.copy(media = ready.media.copy(authorization = auth.copy(profileId = "", peerDeviceId = peer.id,
            source = MediaAuthorizationSource.Tailscale))).remoteInfo()
        for (info in listOf(opening, active)) {
            assertEquals(card.name, info.name)
            assertEquals(card.platform, info.targetPlatform)
            assertEquals(peer.id, info.deviceId)
            assertEquals(RemoteSource.TAILSCALE, info.path.source)
        }
        assertEquals(route.name, active.path.name)
        assertEquals(route.id, active.lines.single().id)
        assertEquals(route.id, active.lineId)
        assertNull(active.nextLineId)
    }

    @Test fun deviceTimeoutUsesTheFailedAttemptNotAnInvitationOrLaterNotices() {
        val failed = assertNotNull(pending.updatedForMedia(MediaUiState(),
            ConnectionState(phase = LinkPhase.Failed, notice = noticeForCode("timeout"))))
        val snapshot = UiSnapshot(pendingConnection = failed)
        assertContains(snapshot.pendingConnectionStatus(), "网络")
        assertFalse("邀请" in snapshot.pendingConnectionStatus())
        val timeout = noticeForCode("timeout")
        assertEquals(snapshot.pendingConnectionStatus(), UiResult.Unavailable(timeout.message, timeout.code).deviceConnectionFailure())
        assertEquals(snapshot.pendingConnectionStatus(), UiSnapshot(connection = ConnectionState(notice = timeout)).deviceConnectionFailure())
        assertContains(snapshot.copy(pendingConnection = failed.copy(submitted = false)).pendingConnectionStatus(), "线路")
        val link = ConnectionState(phase = LinkPhase.Connecting, activity = "正在与设备建立加密连接")
        assertEquals(link.activity, UiSnapshot(pendingConnection = pending, connection = link).pendingConnectionStatus())
    }

    @Test fun phoneAccountRouteChangesOnlyTheDeviceConnectionError() {
        val timeout = noticeForCode("timeout")
        val snapshot = UiSnapshot(connection = ConnectionState(notice = timeout))
        assertEquals(snapshot.deviceConnectionFailure(), snapshot.phoneConnectError(accountDevice = true))
        assertEquals(timeout.message, snapshot.phoneConnectError())
        val mediaError = snapshot.copy(media = MediaUiState(notice = Notice("timeout", "媒体启动超时")))
        assertEquals("媒体启动超时", mediaError.phoneConnectError(accountDevice = true))
        assertEquals("原操作失败", mediaError.phoneConnectError("原操作失败", accountDevice = true))
    }

    @Test fun onlyTheMatchingAttemptSurvivesUntilFirstFrameAndFailureIsRetained() {
        val waiting = ready.media.copy(firstFrame = false)
        val snapshot = ready.copy(media = waiting)
        assertFalse(snapshot.streaming)
        assertFalse(snapshot.inputAllowed)
        assertEquals(MediaPhase.WaitingForFrame.label, snapshot.remoteConnectionStatus())
        assertEquals(0L, snapshot.remoteRuntime(UiRemotePresentation(), 12).elapsedSeconds)
        assertEquals(RemoteStatistics(), snapshot.remoteStatistics())
        val link = ConnectionState(phase = LinkPhase.MediaAuthorized)
        val opening = assertNotNull(pending.updatedForMedia(waiting, link))
        assertTrue(opening.awaitingFrame)
        assertNull(opening.updatedForMedia(ready.media, link))
        assertNull(opening.updatedForMedia(waiting.copy(authorization = auth.copy(profileId = "other")), link))
        val ended = assertNotNull(opening.updatedForMedia(waiting.copy(stopping = true), link))
        assertEquals("transport_closed", ended.failureCode)
        assertContains(assertNotNull(ended.failure), "画面")
        val stopping = waiting.copy(stopping = true, notice = noticeForCode("timeout"))
        val failed = assertNotNull(opening.updatedForMedia(stopping, link))
        assertContains(UiSnapshot(pendingConnection = failed).pendingConnectionStatus(), "画面")
        assertEquals(failed, failed.updatedForMedia(MediaUiState(), ConnectionState(phase = LinkPhase.Idle)))
        val retry = pending.copy(submitted = false)
        assertSame(retry, retry.updatedForMedia(stopping, link))
    }

    @Test fun currentRouteDoesNotFollowNextConnectionSelection() {
        val routes = listOf(ConnectionRoute("current", "真实当前线路", RouteSource.SelfHosted, "direct", true, "", "profile", "peer", grant = "media_session"),
            ConnectionRoute("next", "下次线路", RouteSource.SelfHosted, "relay", true, "", "profile", "peer", grant = "media_session"))
        val snapshot = ready.copy(connection = ConnectionState(routes = RouteSelection(routes, "next"), activePath = "direct"))
        assertEquals("current", snapshot.remoteInfo().lineId)
        assertEquals("真实当前线路", snapshot.remoteInfo().path.name)
        assertEquals("direct", snapshot.remoteInfo().path.label)
    }
    @Test fun operationSubtitleNamesOnlyTheTransportOfTheActiveRoute() {
        val connection = ConnectionState(activeRouteId = "current", activePath = "direct-quic")
        assertEquals("自有服务器 · 打洞直连", ready.copy(connection = connection).remoteInfo().path.operationSubtitle)
        assertEquals("自有服务器 · 中转",
            ready.copy(connection = connection.copy(activePath = "relay-quic")).remoteInfo().path.operationSubtitle)
        assertEquals("自有服务器 · 等待实际路径",
            ready.copy(connection = connection.copy(activeRouteId = "other")).remoteInfo().path.operationSubtitle)
    }
    @Test fun watchAndStoppingCannotReopenControlOrLoseOwner() {
        assertFalse(ready.remoteRuntime(UiRemotePresentation(), 12).watchOnly)
        assertTrue(ready.copy(mode = UiSessionMode.View).remoteRuntime(UiRemotePresentation(), 12).watchOnly)
        val stopping = ready.copy(media = ready.media.copy(stopping = true, stopBusy = true, phase = MediaPhase.Stopping))
        val runtime = stopping.remoteRuntime(UiRemotePresentation(), 12)
        assertTrue(runtime.stopping); assertTrue(runtime.watchOnly); assertFalse(runtime.ended)
        assertEquals(auth, stopping.media.authorization)
    }
    @Test fun missingSamplingAndDimensionsStayUnavailable() {
        val stats = ready.remoteStatistics()
        assertNull(stats.framesPerSecond); assertNull(stats.bitrateMbps); assertNull(stats.roundTripMs)
        assertNull(stats.packetLossPercent); assertNull(stats.resolution)
        assertNull(ready.remoteRuntime(UiRemotePresentation(pointerCaptured = true), 0).pointerCaptured)
        assertNull(ready.remoteRuntime(UiRemotePresentation(), 0).volumePercent)
    }
    @Test fun independentSurfaceUsesOwnFocusButRespectsPanelAndWatchGate() {
        val remote = RemoteSessionState(ready.remoteInfo(), RemoteSessionActions(stop = {}), ready.remoteRuntime(UiRemotePresentation(), 0))
        val movedToMediaWindow = remoteSurfaceOptions(remote, focused = false)
        assertFalse(movedToMediaWindow.nativePointerEnabled); assertTrue(movedToMediaWindow.independentPointerEnabled)
        assertFalse(remoteSurfaceOptions(remote, focused = false, blocked = true).independentPointerEnabled)
        remote.update(remote.info, remote.runtime.copy(watchOnly = true), RemoteStatistics())
        assertFalse(remoteSurfaceOptions(remote, true).independentPointerEnabled)
    }
    @Test fun latencyKeepsMeasurementTargetAndExpiration() {
        val route = ConnectionRoute("current", "线路", RouteSource.SelfHosted, "direct", true, "", "profile", "peer",
            LatencySample(LatencyTarget.Device, "peer", 1, 12.0), grant = "media_session")
        val line = ready.copy(nowMillis = 40_000, connection = ConnectionState(routes = RouteSelection(listOf(route)))).remoteInfo().lines.single()
        assertEquals(RemoteLatencyTarget.DEVICE, line.latencyTarget)
        assertEquals(RemoteMeasurementState.EXPIRED, line.measurementState); assertNull(line.latencyMs)
    }
}
