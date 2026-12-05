// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.session.*
import kotlin.math.roundToInt

internal fun UiSnapshot.remoteInfo(): RemoteSessionInfo {
    val auth = requireNotNull(media.authorization)
    val current = connection.routes.routes.firstOrNull { it.id == auth.routeId }
    val source = when {
        auth.source == MediaAuthorizationSource.Tailscale -> RemoteSource.TAILSCALE
        account.profiles.any { it.id == auth.profileId && it.source == IdentitySource.Official } -> RemoteSource.OFFICIAL
        else -> RemoteSource.SERVER
    }
    val peer = connection.authenticatedPeer?.device?.takeIf { it.id == auth.peerDeviceId && it.profileId == auth.profileId }
    val tailnetPath = remoteTailnetPath()
    val transportLabel = if (source == RemoteSource.TAILSCALE) tailnetPath?.label else when (connection.activePath.takeIf { connection.activeRouteId == auth.routeId }) {
        "tailcat" -> "临时 Tailscale"
        "direct", "direct-quic" -> "打洞直连"
        "relay", "relay-quic" -> "中转"
        else -> null
    }
    return RemoteSessionInfo(peer?.name ?: auth.tailnet?.peerName ?: auth.peerDeviceId, auth.peerDeviceId,
        RemotePath(current?.name ?: connection.activeRouteName ?: source.label,
            if (source == RemoteSource.TAILSCALE) tailnetPath?.label ?: "等待实际路径"
            else connection.activePath ?: current?.path ?: "等待实际路径", source, confirmedTransportLabel = transportLabel),
        lines = connection.routes.routes.filter { it.targetDeviceId == auth.peerDeviceId && it.grant == SessionPurpose.RemoteControl.wire }.map { route ->
            val samples = listOfNotNull(route.latency, account.servers[route.profileId]?.latency,
                connection.latency?.takeIf { it.routeId == route.id && it.sessionId == auth.sessionId },
                tailscale.peers.firstOrNull { route.source == RouteSource.Tailscale && it.id == auth.peerDeviceId }?.latency)
            val sample = samples.filter { (it.target == LatencyTarget.Device && it.targetId == auth.peerDeviceId) ||
                (it.target == LatencyTarget.Server && (it.targetId == route.profileId || it.targetId == account.profiles.firstOrNull { profile -> profile.id == route.profileId }?.url)) }.maxByOrNull { it.measuredAt }
            val status = when {
                sample == null -> RemoteMeasurementState.WAITING
                sample.stale(nowMillis) -> RemoteMeasurementState.EXPIRED
                !sample.reachable -> RemoteMeasurementState.FAILED
                sample.milliseconds == null -> RemoteMeasurementState.WAITING
                else -> RemoteMeasurementState.READY
            }
            RemoteLine(route.id, route.name, if (route.available && route.expiresAt?.let { it <= nowMillis } == true) "候选已过期" else route.reason,
                sample?.milliseconds?.takeIf { status == RemoteMeasurementState.READY }?.roundToInt(),
                when (route.source) { RouteSource.Tailscale -> RemoteSource.TAILSCALE; RouteSource.Official -> RemoteSource.OFFICIAL; else -> RemoteSource.SERVER },
                ok = route.usableAt(nowMillis), offline = !route.available,
                latencyTarget = if (sample?.target == LatencyTarget.Device) RemoteLatencyTarget.DEVICE else RemoteLatencyTarget.SERVER,
                measurementState = status)
        }, lineId = auth.routeId, relay = if (source == RemoteSource.TAILSCALE) tailnetPath?.relayed == true
            else connection.activeRouteId == auth.routeId && connection.activePath in listOf("relay", "relay-quic"),
        streamConfiguration = media.streamConfiguration, nextLineId = connection.routes.selectedId,
        display = media.currentTelemetry()?.display)
}
internal fun UiSnapshot.remoteRuntime(presentation: UiRemotePresentation, elapsedSeconds: Long): RemoteRuntimeState = RemoteRuntimeState(
    active = streaming, watchOnly = !inputAllowed,
    volumePercent = media.platform.volume.takeIf { media.platform.volumeAvailable },
    fullscreen = media.platform.fullscreen, minimized = presentation.minimized,
    stopping = media.stopping || media.stopBusy, ended = !media.retainsResources,
    elapsedSeconds = elapsedSeconds, pointerCaptured = presentation.pointerCaptured.takeIf { presentation.size != null && presentation.input.relativePointer },
    error = media.notice?.message,
)
/** 显示器尺寸用于标注是否跟随被控端，统计保留实际接收尺寸；码率及 RTT 均来自当前媒体流。 */
internal fun UiSnapshot.remoteStatistics(): RemoteStatistics {
    val telemetry = media.currentTelemetry()
    val playing = telemetry?.takeIf { media.canPresent && !media.stopBusy }
    return RemoteStatistics(framesPerSecond = media.presentedFramesPerSecond(),
        bitrateMbps = playing?.bitrateMbps, roundTripMs = playing?.roundTripMs,
        packetLossPercent = playing?.packetLossPercent, resolution = playing?.resolution,
        transport = telemetry?.transport?.let { transport ->
            if (transport == "Tailscale") "$transport · ${remoteTailnetPath()?.label ?: "路径待确认"}" else transport
        })
}
