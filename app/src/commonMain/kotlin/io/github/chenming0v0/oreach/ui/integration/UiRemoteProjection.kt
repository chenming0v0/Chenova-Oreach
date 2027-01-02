// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.session.*
import kotlin.math.roundToInt

private fun UiSnapshot.remoteSource(profileId: String?, tailnet: Boolean) = when {
    tailnet -> RemoteSource.TAILSCALE
    account.profiles.any { it.id == profileId && it.source == IdentitySource.Official } -> RemoteSource.OFFICIAL
    else -> RemoteSource.SERVER
}

/** 连接和媒体分别发布。媒体首帧只能归属本次认证的对端，不能复用上次会话的名称或协助编号。 */
internal fun ConnectionState.authenticatedDeviceFor(auth: MediaAuthorization): SavedDevice? = authenticatedPeer?.takeIf {
    auth.source == MediaAuthorizationSource.ControlPlane && it.sessionId == auth.sessionId &&
        it.deviceId == auth.peerDeviceId && it.device.id == auth.peerDeviceId && it.device.profileId == auth.profileId
}?.device

/** 来源切换只影响卡片名称和平台。授权、线路和重试仍绑定实际连接的设备键。 */
private fun UiSnapshot.remoteDisplay(device: SavedDevice): UiDevice? {
    if (device.assistId != null || !matchesPartnerOwner(device)) return null
    val key = device.trustKey
    return deviceRows().singleOrNull { !it.local && key in it.memberKeys }
}

internal fun UiSnapshot.pendingRemoteInfo(): RemoteSessionInfo {
    val device = requireNotNull(remotePendingConnection).device
    val source = remoteSource(device.profileId, device.profileId == TAILSCALE_IDENTITY)
    val target = remoteDisplay(device)
    val fallbackName = if (device.profileId == TAILSCALE_IDENTITY) tailscaleDisplayName(device.name) else device.name
    return RemoteSessionInfo(target?.displayName ?: fallbackName, device.id, RemotePath(source.label, "等待实际路径", source),
        targetPlatform = target?.platform ?: "unknown")
}

private const val FRAME_TIMEOUT = "等待远程画面超时，请检查对端的屏幕共享状态和双方网络后重试。"

/** 设备连接可由快捷入口或手选线路发起，两者都不要求邀请。 */
private fun deviceFailure(code: String?, message: String, tailnet: Boolean = false): String = when (code) {
    "timeout" -> if (tailnet) "连接超时，请确认双方 Tailscale 在线，且对端已打开辰夕易达。"
        else "连接超时，请确认对端已打开辰夕易达，并检查双方网络和防火墙后重试。"
    "identity_changed" -> "目标设备身份已变化，已停止连接。请返回设备列表核对目标。"
    else -> message
}

internal fun UiResult.Unavailable.deviceConnectionFailure(): String = deviceFailure(code, reason)

internal fun UiSnapshot.deviceConnectionFailure(): String? =
    if (media.notice != null) remoteConnectionStatus()
    else connection.notice?.let { deviceFailure(it.code, it.message, connection.selectedDevice?.profileId == TAILSCALE_IDENTITY) }

internal fun UiSnapshot.pendingConnectionStatus(): String {
    val pending = remotePendingConnection ?: return remoteConnectionStatus()
    val tailnet = pending.device.profileId == TAILSCALE_IDENTITY
    if (pending.failure != null) return when {
        pending.failureCode == "timeout" && pending.awaitingFrame -> FRAME_TIMEOUT
        pending.failureCode == "timeout" && !pending.submitted -> "准备连接或查询设备线路超时，请检查网络后重试。"
        else -> deviceFailure(pending.failureCode, pending.failure, tailnet)
    }
    return when {
        connection.phase == LinkPhase.Stopping -> "正在结束上一次连接"
        connection.phase == LinkPhase.Unknown -> "正在准备连接"
        pending.submitted -> connection.activity ?: connection.phase.label
        tailnet && (!tailscale.ready || tailscale.busy) -> "正在准备 Tailscale 连接"
        connection.routesBusy -> "正在查询设备线路"
        else -> "正在连接设备"
    }
}

internal fun UiSnapshot.remoteConnectionStatus(): String = when {
    media.notice?.code == "timeout" -> if (!media.firstFrame) FRAME_TIMEOUT else "远程会话超时，请检查双方网络后重试。"
    media.notice != null -> media.notice.message
    media.stopping || media.stopBusy -> MediaPhase.Stopping.label
    media.phase == MediaPhase.Streaming && !media.firstFrame -> MediaPhase.WaitingForFrame.label
    else -> media.phase.label
}

internal fun UiSnapshot.remoteInfo(): RemoteSessionInfo {
    val auth = requireNotNull(media.authorization)
    val source = remoteSource(auth.profileId, auth.source == MediaAuthorizationSource.Tailscale)
    val routes = connection.routes.routes.filter { route ->
        route.targetDeviceId == auth.peerDeviceId && route.grant == SessionPurpose.RemoteControl.wire &&
            when (route.source) {
                RouteSource.Tailscale -> source == RemoteSource.TAILSCALE && route.profileId == null
                RouteSource.Official, RouteSource.SelfHosted -> source != RemoteSource.TAILSCALE && route.profileId == auth.profileId
                RouteSource.Direct -> false
            }
    }
    val current = routes.singleOrNull { it.id == auth.routeId }
    val active = connection.takeIf {
        it.activeRouteId == auth.routeId && (it.sessionId == null || it.sessionId == auth.sessionId) &&
            (it.peerDeviceId == null || it.peerDeviceId == auth.peerDeviceId) &&
            (it.activeProfileId == null || it.activeProfileId == auth.profileId)
    }
    val peer = connection.authenticatedDeviceFor(auth)
    val target = remoteDisplay(peer ?: auth.targetDevice())
    val tailnetPath = remoteTailnetPath()
    val transportLabel = if (source == RemoteSource.TAILSCALE) tailnetPath?.label else when (active?.activePath) {
        "tailcat" -> "临时 Tailscale"
        "direct", "direct-quic" -> "打洞直连"
        "relay", "relay-quic" -> "中转"
        else -> null
    }
    val peerDisplayName = peer?.let { if (it.profileId == TAILSCALE_IDENTITY) tailscaleDisplayName(it.name) else it.name }
    val rawRouteName = current?.name ?: active?.activeRouteName
    val routeName = if (source == RemoteSource.TAILSCALE) rawRouteName?.let(::tailscaleDisplayName) ?: source.label
        else rawRouteName ?: source.label
    return RemoteSessionInfo(target?.displayName ?: peerDisplayName ?: auth.tailnet?.peerName?.let(::tailscaleDisplayName) ?: auth.peerDeviceId, auth.peerDeviceId,
        RemotePath(routeName,
            if (source == RemoteSource.TAILSCALE) tailnetPath?.label ?: "等待实际路径"
            else active?.activePath ?: current?.path ?: "等待实际路径", source, confirmedTransportLabel = transportLabel),
        lines = routes.map { route ->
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
            RemoteLine(route.id, if (route.source == RouteSource.Tailscale) tailscaleDisplayName(route.name) else route.name,
                if (route.available && route.expiresAt?.let { it <= nowMillis } == true) "候选已过期" else route.reason,
                sample?.milliseconds?.takeIf { status == RemoteMeasurementState.READY }?.roundToInt(),
                when (route.source) { RouteSource.Tailscale -> RemoteSource.TAILSCALE; RouteSource.Official -> RemoteSource.OFFICIAL; else -> RemoteSource.SERVER },
                ok = route.usableAt(nowMillis), offline = !route.available,
                latencyTarget = if (sample?.target == LatencyTarget.Device) RemoteLatencyTarget.DEVICE else RemoteLatencyTarget.SERVER,
                measurementState = status)
        }, lineId = auth.routeId, relay = if (source == RemoteSource.TAILSCALE) tailnetPath?.relayed == true
            else active?.activePath in listOf("relay", "relay-quic"),
        streamConfiguration = media.streamConfiguration,
        nextLineId = connection.routes.selectedId?.takeIf { id -> routes.any { it.id == id } },
        display = media.currentTelemetry()?.display, targetPlatform = target?.platform ?: "unknown")
}
internal fun UiSnapshot.remoteRuntime(presentation: UiRemotePresentation, elapsedSeconds: Long): RemoteRuntimeState = RemoteRuntimeState(
    active = streaming, watchOnly = !inputAllowed,
    volumePercent = media.platform.volume.takeIf { media.platform.volumeAvailable },
    fullscreen = media.platform.fullscreen, minimized = presentation.minimized,
    stopping = media.stopping || media.stopBusy, ended = !media.retainsResources,
    elapsedSeconds = if (streaming) elapsedSeconds else 0L,
    pointerCaptured = presentation.pointerCaptured.takeIf { presentation.size != null && presentation.input.relativePointer },
    error = media.notice?.let { remoteConnectionStatus() },
)
/** 显示器尺寸用于标注是否跟随被控端，统计保留实际接收尺寸；码率及 RTT 均来自当前媒体流。 */
internal fun UiSnapshot.remoteStatistics(): RemoteStatistics {
    if (!streaming || media.stopBusy) return RemoteStatistics()
    val playing = media.currentTelemetry()
    return RemoteStatistics(framesPerSecond = media.presentedFramesPerSecond(),
        bitrateMbps = playing?.bitrateMbps, roundTripMs = playing?.roundTripMs,
        packetLossPercent = playing?.packetLossPercent, resolution = playing?.resolution,
        transport = playing?.transport?.let { transport ->
            if (transport == "Tailscale") "$transport · ${remoteTailnetPath()?.label ?: "路径待确认"}" else transport
        }, negotiatedCodec = media.presentedNegotiatedCodec())
}

/** 只标注本次已呈现流的协商值；不是实际编码器参数，也不读取可随时修改的下次偏好。 */
private fun MediaUiState.presentedNegotiatedCodec(): String? {
    if (!canPresent || stopBusy) return null
    val auth = authorization ?: return null
    val currentTarget = target ?: return null
    val config = streamConfiguration
    val attempt = config.attempt ?: return null
    val current = config.currentStream ?: return null
    if (config.currentStreamRetired || config.currentChange?.pending == true ||
        config.phase !in setOf(StreamConfigurationPhase.StreamingUnconfirmed, StreamConfigurationPhase.Confirmed) ||
        attempt.sessionId != auth.sessionId || attempt.authorizationGeneration != auth.generation ||
        currentTarget.generation != auth.generation || attempt.target != currentTarget ||
        current.target != currentTarget || current.attempt != attempt || current.streamRevision == 0uL) return null
    return current.options?.codec?.takeIf { it in setOf("h264", "hevc", "av1") }
}
