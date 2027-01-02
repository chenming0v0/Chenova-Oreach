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

/** UI 快照可能落后于引擎或账号状态。查线和真正提交时都从对应 store 取最新身份。 */
internal fun UiRuntime.currentDeviceSnapshot() = state.value.copy(
    account = accounts.state.value, connection = connections.state.value, tailscale = tunnels.state.value, nowMillis = clock(),
    library = library.state.value, localAssistIds = localAssistIds.toMap(), media = media.state.value, mode = sessionMode,
)

internal fun UiRuntime.targetProblem(device: SavedDevice): UiResult.Unavailable? = currentDeviceSnapshot().targetProblem(device)

private fun UiSnapshot.targetProblem(device: SavedDevice): UiResult.Unavailable? {
    if (isLocalDevice(device)) return noticeForCode("self_target").unavailable()
    if (device.assistId != null || device.id != device.id.trim()) return noticeForCode("source_mismatch").unavailable()
    if (device.profileId == TAILSCALE_IDENTITY) {
        val node = tailscale
        if (node.identityKnown && !node.loggedIn) return UiResult.Unavailable("请先登录 Tailscale", "unauthorized")
        if (!node.ready) return UiResult.Unavailable("Tailscale 尚未就绪", "network_not_initialized")
        val peer = node.peers.singleOrNull { it.id == device.id }
        if (peer?.online != true) return UiResult.Unavailable("该设备当前不在 Tailscale 在线节点列表中", "device_offline")
        if (!node.hasNodeIdentity(peer)) return noticeForCode("route_unavailable").unavailable()
        if (peer.sameAccount != true) return UiResult.Unavailable("未确认同一 Tailscale 账号，无法直接远控", "permission_denied")
    } else {
        val profile = account.controls[device.profileId]
        val now = nowMillis / 1000
        if (profile == null || !profile.usableAt(now) || !account.routeAllowed(device.profileId, now) ||
            device.ownerAccount != profile.accountId || device.ownerInstance != profile.instanceId)
            return UiResult.Unavailable("设备所属账号或服务器已变化，请刷新设备列表", "source_mismatch")
        val target = account.servers[profile.profileId]?.devices?.singleOrNull { it.profileId == profile.profileId && it.id == device.id }
        if (target == null || !target.onlineAt(now) || !target.acceptingSessions) return noticeForCode("device_offline").unavailable()
    }
    // 聚合只影响展示。原目标已从主行消失时，拒绝旧操作，不能追随别名或来源标签重新选设备。
    val row = deviceRows().singleOrNull { it.device.sameRecord(device) }
        ?: return UiResult.Unavailable("设备来源已变化，请重新选择设备", "source_mismatch")
    if (row.local) return noticeForCode("self_target").unavailable()
    return null
}

/** 先发布串流页，再等待连接锁、引擎就绪和线路查询。 */
internal suspend fun UiRuntime.openDeviceConnection(action: UiAction.ConnectDevice): UiResult {
    val before = currentDeviceSnapshot()
    // TS 首次初始化或短暂重连时允许等待引擎。已知本机和过期账号目标不能先打开串流页。
    if (action.device.profileId == TAILSCALE_IDENTITY && (!before.tailscale.initialized || before.tailscale.reconnecting)) {
        if (before.isLocalDevice(action.device)) return noticeForCode("self_target").unavailable()
    } else {
        val problem = before.targetProblem(action.device)
        if (problem != null) return problem
    }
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
        if (currentDeviceSnapshot().isLocalDevice(action.device)) noticeForCode("self_target").unavailable()
        else UiResult.Unavailable("连接已取消")
    } catch (error: Exception) {
        noticeFor(error).unavailable()
    } finally {
        if (deviceConnectionJob === operation) deviceConnectionJob = null
        publish()
    }
    if (pendingConnection === pending) {
        val failure = result as? UiResult.Unavailable
        pendingConnection = if (failure?.code == "self_target") null
            else pending.copy(submitted = failure == null, failure = failure?.reason, failureCode = failure?.code)
        publish()
    }
    return result
}

/** 在同一把连接锁内完成选线和启动，第二次点击会看到第一次拨号后的状态。 */
internal suspend fun UiRuntime.connectDevice(action: UiAction.ConnectDevice, generation: Int): UiResult = withTimeoutOrNull(30_000) {
    val device = action.device
    if (currentDeviceSnapshot().isLocalDevice(device)) return@withTimeoutOrNull noticeForCode("self_target").unavailable()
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
        }
        targetProblem(device)?.let { return@withTimeoutOrNull it }
        if (connections.generation != generation) return@withTimeoutOrNull noticeForCode("state_conflict").unavailable()
        connections.updateRoutes(accounts.state.value, tunnels.state.value)
        var current = connections.state.value
        if (current.busy || current.phase != LinkPhase.Idle || media.state.value.retainsResources)
            return@withTimeoutOrNull UiResult.Unavailable("当前连接状态已变化", "busy")
        val sameTarget = current.selectedDevice?.sameRecord(device) == true && current.routeTarget == device.id && current.purpose == SessionPurpose.RemoteControl
        if (!sameTarget || (!current.routesBusy && (wait > 0 || current.preferredRoute(device, clock()) == null))) {
            connections.selectDevice(device)
            connections.discoverRoutes(device.id, purpose = SessionPurpose.RemoteControl)
        }
        current = connections.state.first { !it.routesBusy }
        if (connections.generation != generation || current.selectedDevice?.sameRecord(device) != true || current.routeTarget != device.id)
            return@withTimeoutOrNull UiResult.Unavailable("目标已变化，请重新选择设备", "state_conflict")
        val route = current.preferredRoute(device, clock())
        if (route != null) return@withTimeoutOrNull connectSelected(UiAction.Connect(device, route.id, action.mode, true))
        targetProblem(device)?.let { return@withTimeoutOrNull it }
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
    val problem = targetProblem(action.device)
    return when {
        problem != null -> problem
        !action.userConfirmed -> UiResult.Unavailable("连接需要用户明确确认")
        !current.canStart || media.state.value.retainsResources -> UiResult.Unavailable("当前连接尚未停止或线路仍在查询")
        !media.available(MediaRole.Client) -> UiResult.Unavailable(media.state.value.platform.clientReason)
        current.purpose != SessionPurpose.RemoteControl || current.selectedDevice?.sameRecord(action.device) != true ||
            current.routeTarget != action.device.id -> UiResult.Unavailable("目标已变化，请重新查询并确认线路", "source_mismatch")
        route == null || route.expiresAt == null || !route.available || route.targetDeviceId != action.device.id -> UiResult.Unavailable("所选线路已失效，请重新确认")
        route.source == RouteSource.Tailscale && !tunnels.state.value.ready -> UiResult.Unavailable("Tailscale 尚未就绪")
        route.source != RouteSource.Tailscale && route.profileId != action.device.profileId -> UiResult.Unavailable("线路与目标账号来源不一致")
        route.source == RouteSource.Tailscale && (action.device.profileId != TAILSCALE_IDENTITY || route.profileId != null) ->
            UiResult.Unavailable("请选择 Tailscale 来源的目标", "source_mismatch")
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
