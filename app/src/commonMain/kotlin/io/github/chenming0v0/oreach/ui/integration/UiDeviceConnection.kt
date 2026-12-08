// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** 先发布串流页，再等待连接锁、引擎就绪和线路查询。 */
internal suspend fun UiRuntime.openDeviceConnection(action: UiAction.ConnectDevice): UiResult {
    if (state.value.isLocalDevice(action.device)) return UiResult.Unavailable("这是本机，请在另一台设备上发起远程协助")
    val link = connections.state.value
    if (pendingConnection?.failure == null && pendingConnection != null ||
        link.phase !in listOf(LinkPhase.Unknown, LinkPhase.Idle, LinkPhase.Stopping, LinkPhase.Failed) ||
        media.state.value.let { it.retainsResources && !it.stopBusy })
        return UiResult.Unavailable("已有连接正在进行", "busy")
    val pending = UiPendingConnection(action.device, action.mode, clock())
    pendingConnection = pending
    publish()
    val generation = connections.generation
    var operation: Job? = null
    val result = try {
        coroutineScope {
            operation = currentCoroutineContext().job
            deviceConnectionJob = operation
            connectionGate.withLock { connectDevice(action, generation) }
        }
    } catch (cancelled: CancellationException) {
        if (pendingConnection === pending) pendingConnection = null
        currentCoroutineContext().ensureActive()
        UiResult.Unavailable("连接已取消")
    } catch (error: Exception) {
        UiResult.Unavailable(noticeFor(error).message)
    } finally {
        if (deviceConnectionJob === operation) deviceConnectionJob = null
        publish()
    }
    if (pendingConnection === pending) {
        pendingConnection = pending.copy(submitted = result !is UiResult.Unavailable,
            failure = (result as? UiResult.Unavailable)?.reason)
        publish()
    }
    return result
}

/** 在同一把连接锁内完成选线和启动，第二次点击会看到第一次拨号后的状态。 */
internal suspend fun UiRuntime.connectDevice(action: UiAction.ConnectDevice, generation: Int): UiResult = withTimeoutOrNull(30_000) {
    val device = action.device
    if (state.value.isLocalDevice(device)) return@withTimeoutOrNull UiResult.Unavailable("这是本机，请在另一台设备上发起远程协助")
    val link = connections.state.first { it.phase != LinkPhase.Unknown && it.phase != LinkPhase.Stopping }
    if (link.phase == LinkPhase.Failed) return@withTimeoutOrNull link.notice?.unavailable()
        ?: UiResult.Unavailable("连接状态异常，请先停止当前连接", "invalid_state")
    if (link.busy || link.phase != LinkPhase.Idle) return@withTimeoutOrNull UiResult.Unavailable("已有连接正在进行", "busy")
    val currentMedia = media.state.first { !it.retainsResources || !it.stopBusy }
    if (currentMedia.retainsResources) return@withTimeoutOrNull currentMedia.notice?.unavailable()
        ?: UiResult.Unavailable("请先结束当前远控会话", "busy")
    if (!media.available(MediaRole.Client)) return@withTimeoutOrNull UiResult.Unavailable(media.platformState.clientReason, "unsupported")
    if (link.info?.capabilities?.let { it["direct_udp"] == true || it["tailscale"] == true } != true)
        return@withTimeoutOrNull noticeForCode("unsupported").unavailable()

    val tailnet = device.profileId == TAILSCALE_IDENTITY
    var problem = Notice("route_unavailable", "设备当前没有可用线路")
    val waits = if (tailnet) listOf(0L, 500L, 1_500L) else listOf(0L)
    for (wait in waits) {
        if (wait > 0) delay(wait)
        if (tailnet && (wait > 0 || !tunnels.state.value.ready || tunnels.state.value.busy)) {
            tunnelOperation { if (tunnels.state.value.initialized) tunnels.refresh() else tunnels.initialize() }
            val node = tunnels.state.value
            if (!node.ready) {
                problem = node.notice ?: if (node.reconnecting) Notice("network_not_initialized", "Tailscale 正在重连")
                    else Notice("unauthorized", "请先登录 Tailscale")
                if (problem.code in transientRouteErrors) continue
                return@withTimeoutOrNull problem.unavailable()
            }
            if (node.peers.none { it.id == device.id && it.online })
                return@withTimeoutOrNull UiResult.Unavailable("该设备当前不在 Tailscale 在线节点列表中", "device_offline")
        }
        if (connections.generation != generation) return@withTimeoutOrNull noticeForCode("state_conflict").unavailable()
        connections.updateRoutes(accounts.state.value, tunnels.state.value)
        var current = connections.state.value
        if (current.busy || current.phase != LinkPhase.Idle || media.state.value.retainsResources)
            return@withTimeoutOrNull UiResult.Unavailable("当前连接状态已变化", "busy")
        val sameTarget = current.selectedDevice?.trustKey == device.trustKey && current.routeTarget == device.id && current.purpose == SessionPurpose.RemoteControl
        if (!sameTarget || (!current.routesBusy && (wait > 0 || current.preferredRoute(device, clock()) == null))) {
            connections.selectDevice(device)
            connections.discoverRoutes(device.id, purpose = SessionPurpose.RemoteControl)
        }
        current = connections.state.first { !it.routesBusy }
        if (connections.generation != generation || current.selectedDevice?.trustKey != device.trustKey || current.routeTarget != device.id)
            return@withTimeoutOrNull UiResult.Unavailable("目标已变化，请重新选择设备", "state_conflict")
        val route = current.preferredRoute(device, clock())
        if (route != null) return@withTimeoutOrNull connectSelected(UiAction.Connect(device, route.id, action.mode, true))
        val rejected = current.routes.routes.firstOrNull { if (tailnet) it.source == RouteSource.Tailscale else it.profileId == device.profileId }
        problem = current.routeNotice ?: rejected?.unavailableCode?.let(::noticeForCode) ?: Notice("route_unavailable", "设备当前没有可用线路")
        if (problem.code !in transientRouteErrors) break
    }
    problem.unavailable()
} ?: UiResult.Unavailable("等待连接准备或查询设备线路超时，请重试", "timeout")

private val transientRouteErrors = setOf("route_unavailable", "route_expired", "network_not_initialized", "timeout", "unavailable", "io")

private fun Notice.unavailable() = UiResult.Unavailable(message, code)

private fun ConnectionState.preferredRoute(device: SavedDevice, now: Long): ConnectionRoute? {
    val available = routes.routes.filter { canConnectRoute(device, it.id, now) }
    return available.firstOrNull { it.id == routes.selectedId } ?: available.firstOrNull { it.path != "relay-quic" } ?: available.firstOrNull()
}

internal fun UiRuntime.connectSelected(action: UiAction.Connect): UiResult {
    val current = connections.state.value
    val route = current.routes.routes.firstOrNull { it.id == action.routeId }
    return when {
        state.value.isLocalDevice(action.device) -> UiResult.Unavailable("这是本机，请在另一台设备上发起远程协助")
        !action.userConfirmed -> UiResult.Unavailable("连接需要用户明确确认")
        !current.canStart || media.state.value.retainsResources -> UiResult.Unavailable("当前连接尚未停止或线路仍在查询")
        !media.available(MediaRole.Client) -> UiResult.Unavailable(media.state.value.platform.clientReason)
        current.selectedDevice?.trustKey != action.device.trustKey || current.routeTarget != action.device.id -> UiResult.Unavailable("目标已变化，请重新查询并确认线路")
        route == null || route.expiresAt == null || !route.available || route.targetDeviceId != action.device.id -> UiResult.Unavailable("所选线路已失效，请重新确认")
        route.source == RouteSource.Tailscale && !tunnels.state.value.ready -> UiResult.Unavailable("Tailscale 尚未就绪")
        route.source != RouteSource.Tailscale && route.profileId != action.device.profileId -> UiResult.Unavailable("线路与目标账号来源不一致")
        route.source == RouteSource.Tailscale && action.device.profileId != TAILSCALE_IDENTITY -> UiResult.Unavailable("请选择 Tailscale 来源的目标")
        route.grant != SessionPurpose.RemoteControl.wire || route.source == RouteSource.Direct -> UiResult.Unavailable("所选线路未授权远程控制，请重新查询")
        !route.usableAt(clock()) -> noticeForCode("route_expired").let { UiResult.Unavailable(it.message, it.code) }
        else -> {
            media.prepareNextStart()
            sessionMode = action.mode
            connections.selectRoute(route.id)
            connections.connectTarget(action.device.id, SessionPurpose.RemoteControl, true, route.id)
            connections.state.value.notice?.let { UiResult.Unavailable(it.message, it.code) } ?: UiResult.Accepted("正在建立设备连接")
        }
    }
}
