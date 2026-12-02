// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.remotemount

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.session.*
import kotlin.test.*

class RemoteMountProjectionTest {
    private val auth = MediaAuthorization("current", "profile", "session", "peer", "public", MediaRole.Client, 7u, Long.MAX_VALUE)
    private val ready = UiSnapshot(media = MediaUiState(authorization = auth, target = MediaTarget(10u, 7u),
        phase = MediaPhase.Streaming, firstFrame = true, platform = MediaPlatformState(inputAvailable = true, inputEnabled = true)), nowMillis = 10_000)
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
