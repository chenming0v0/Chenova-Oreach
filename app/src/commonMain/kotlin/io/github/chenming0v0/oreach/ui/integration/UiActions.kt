// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun UiRuntime.execute(action: UiAction): UiResult = when (action) {
    is UiAction.Login -> withProfile(action.profileId) { accounts.login(action.username, action.password) }
    is UiAction.Logout -> withProfile(action.profileId) { accounts.logout() }
    UiAction.LogoutAll -> {
        var failure: UiResult.Unavailable? = null
        accounts.state.value.profiles.filter { it.id in accounts.state.value.storedProfileIds }.forEach { profile ->
            val result = withProfile(profile.id) { accounts.logout() }
            if (result is UiResult.Unavailable) failure = result
        }
        if (tunnels.state.value.loggedIn) {
            val result = tunnelOperation { tunnels.logout() }
            if (result is UiResult.Unavailable) failure = result
        }
        failure ?: UiResult.Completed("已退出全部登录")
    }
    is UiAction.SaveProfile -> accountOperation {
        accounts.saveProfile(action.name, action.url, action.fingerprint, action.certificate, action.trustConfirmed, action.existingProfileId)
    }
    is UiAction.RemoveProfile -> withProfile(action.profileId) { accounts.removeSelected() }
    is UiAction.SelectProfile -> withProfile(action.profileId) { }
    is UiAction.PinIdentity -> accountOperation { accounts.pinIdentity(action.identityId) }
    UiAction.RefreshAccounts -> accountOperation { accounts.refreshAccounts() }
    is UiAction.RefreshRegistrationMode -> withProfile(action.profileId) { accounts.refreshRegistrationMode(action.profileId) }
    is UiAction.RegisterAccount -> withProfile(action.profileId) {
        accounts.registerAccount(action.profileId, action.username, action.password, action.inviteCode)
    }
    is UiAction.RenameDevice -> {
        val result = withProfile(action.profileId) {
            accounts.renameDevice(action.profileId, action.deviceId, action.displayName, action.userConfirmed)
        }
        if (result !is UiResult.Completed) result else {
            val device = accounts.state.value.servers[action.profileId]?.devices?.firstOrNull {
                it.profileId == action.profileId && it.id == action.deviceId
            }
            if (device == null) UiResult.Unavailable("服务器已更新，但设备列表暂时无法刷新") else {
                library.rename(action.profileId, action.deviceId, device.name).join()
                library.state.value.notice?.let { UiResult.Unavailable("服务器名称已更新；本地收藏或最近记录同步失败：${it.message}") }
                    ?: UiResult.Completed("设备名称已更新")
            }
        }
    }
    is UiAction.MoreDevices -> accountOperation { accounts.loadMoreDevices(action.profileId) }
    is UiAction.RevokeDevice -> revokeDevice(action)
    UiAction.InitializeTailscale -> tunnelOperation { tunnels.initialize() }
    UiAction.LoginTailscale -> {
        val ready = if (!tunnels.state.value.initialized) tunnelOperation { tunnels.initialize() } else UiResult.Completed("")
        if (ready is UiResult.Unavailable) ready else tunnelOperation { tunnels.loginInteractive() }
    }
    is UiAction.LoginTailscaleKey -> {
        val ready = if (!tunnels.state.value.initialized) tunnelOperation { tunnels.initialize() } else UiResult.Completed("")
        if (ready is UiResult.Unavailable) ready else tunnelOperation { tunnels.loginAuthKey(action.key) }
    }
    UiAction.LogoutTailscale -> tunnelOperation { tunnels.logout() }
    is UiAction.IssueAssistCode -> connectionGate.withLock {
        val profile = accounts.state.value.controls[action.profileId]
        if (profile?.listeningAt(clock() / 1000) != true || !media.available(MediaRole.Host)) UiResult.Unavailable("本机被控尚未就绪")
        else UiResult.Completed("验证码已生成", assistCode = connections.issueAssistCode(action.profileId))
    }
    is UiAction.Discover -> discover(action.device, action.port)
    is UiAction.CancelDiscovery -> connectionGate.withLock {
        val state = connections.state.value
        if (state.routesBusy && state.selectedDevice?.trustKey == action.deviceKey) connections.invalidateRoutes()
        UiResult.Completed("已关闭线路查询")
    }
    is UiAction.SelectRoute -> {
        val state = connections.state.value
        if (action.routeId != null && state.routes.routes.none { it.id == action.routeId && it.usableAt(clock()) })
            UiResult.Unavailable("线路不可用或已过期，请刷新并重新确认")
        else {
            connections.selectRoute(action.routeId)
            UiResult.Completed(if (media.state.value.retainsResources || state.busy) "线路选择用于下次连接；当前切换需要断开重连" else "线路选择已更新")
        }
    }
    is UiAction.MeasureServer -> accountOperation { accounts.measureServer(action.profileId) }
    UiAction.MeasureServers -> {
        val profiles = accounts.state.value.profiles
        val failures = profiles.mapNotNull { profile ->
            (accountOperation { accounts.measureServer(profile.id) } as? UiResult.Unavailable)
                ?.let { "${profile.name}：${it.reason}" }
        }
        when {
            profiles.isEmpty() -> UiResult.Unavailable("暂无可测速的服务器")
            failures.isNotEmpty() -> UiResult.Unavailable(failures.joinToString("\n"))
            else -> UiResult.Completed("到服务器的 HTTPS 耗时已更新。")
        }
    }
    is UiAction.MeasureDevice -> when {
        action.device.profileId == TAILSCALE_IDENTITY -> tunnelOperation { tunnels.ping(action.device.id) }
        connections.state.value.phase == LinkPhase.Connected && connections.state.value.authenticatedPeer?.device?.trustKey == action.device.trustKey -> {
            connections.probe("oreach-rtt")
            UiResult.Accepted("正在测量到设备的加密 RTT")
        }
        else -> UiResult.Unavailable("此设备当前没有可测量的加密会话；可刷新候选线路查看后端测量")
    }
    is UiAction.ConnectDevice -> {
        val selected = connectionGate.withLock {
            val device = action.device
            var current = connections.state.value
            if (state.value.isLocalDevice(device) || media.state.value.retainsResources) return@withLock null
            if (current.selectedDevice?.trustKey != device.trustKey || current.routeTarget != device.id ||
                !current.routesBusy && current.routes.routes.none { current.canConnectRoute(device, it.id, clock()) }) {
                if (current.busy) return@withLock null
                connections.updateRoutes(accounts.state.value, tunnels.state.value)
                connections.selectDevice(device)
                connections.discoverRoutes(device.id, purpose = SessionPurpose.RemoteControl)
            }
            current = withTimeoutOrNull(30_000) { connections.state.first { !it.routesBusy } } ?: return@withLock null
            val available = current.routes.routes.filter { current.canConnectRoute(device, it.id, clock()) }
            available.firstOrNull { it.id == current.routes.selectedId } ?: available.firstOrNull { it.path != "relay-quic" } ?: available.firstOrNull()
        }
        if (selected == null) UiResult.Unavailable(connections.state.value.routeNotice?.message ?: "设备当前没有可用线路")
        else execute(UiAction.Connect(action.device, selected.id, action.mode, true))
    }
    is UiAction.Connect -> connectionGate.withLock {
        val current = connections.state.value
        val route = current.routes.routes.firstOrNull { it.id == action.routeId }
        when {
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
    is UiAction.Assist -> connectionGate.withLock {
        val profile = accounts.state.value.controls[action.profileId]
        if (profile == null || !profile.usableAt(clock() / 1000) || accounts.state.value.identities.none {
                it.id == action.profileId && it.validAt(clock() / 1000)
            }) return@withLock UiResult.Unavailable("请先登录伙伴所在的服务器")
        if (!connections.state.value.canStart || media.state.value.retainsResources) return@withLock UiResult.Unavailable("请先结束当前连接")
        if (!media.available(MediaRole.Client)) return@withLock UiResult.Unavailable(media.state.value.platform.clientReason)
        if (!action.username.matches(Regex("[a-z0-9_]{3,32}")) || !action.deviceCode.matches(Regex("[A-Z0-9]{10}")))
            return@withLock UiResult.Unavailable("请填写对方的登录账号和十位设备验证码")
        sessionMode = UiSessionMode.Control
        media.prepareNextStart()
        connections.assist(profile, action.username, action.deviceCode, action.routeProfileId)
        UiResult.Accepted("正在连接伙伴设备")
    }
    UiAction.Stop -> { connections.disconnect(); UiResult.Accepted("正在停止连接并释放媒体资源") }
    is UiAction.PrepareReconnect -> {
        connections.disconnect()
        val released = withTimeoutOrNull(30_000) {
            connections.state.first { !it.busy && it.phase != LinkPhase.Stopping }
            media.state.first { !it.retainsResources || (!it.stopBusy && it.notice != null) }
        }
        if (released == null || connections.state.value.phase != LinkPhase.Idle || media.state.value.retainsResources) UiResult.Unavailable("旧会话尚未释放，请重试停止")
        else { sessionMode = action.mode; discover(action.device, "") }
    }
    is UiAction.SetInputEnabled -> when {
        action.enabled && sessionMode == UiSessionMode.View -> UiResult.Unavailable("观看模式不允许发送输入")
        sessionMode == UiSessionMode.View -> UiResult.Completed("观看模式已关闭输入")
        !media.state.value.canControl || !media.state.value.platform.inputAvailable -> UiResult.Unavailable("当前会话输入不可用")
        else -> { media.setInputEnabled(action.enabled); UiResult.Accepted() }
    }
    is UiAction.SetVolume -> if (!media.state.value.canPresent || !media.state.value.platform.volumeAvailable || action.percent !in 0..100)
        UiResult.Unavailable("当前平台不支持此音量操作") else { media.setVolume(action.percent); UiResult.Accepted() }
    is UiAction.SetFullscreen -> if (!media.state.value.canPresent || !media.state.value.platform.fullscreenAvailable)
        UiResult.Unavailable("当前平台不支持全屏切换") else { media.setFullscreen(action.enabled); UiResult.Accepted() }
    is UiAction.SaveNextStreamConfiguration -> when (val result = media.streamConfigurations.saveNextStart(action.value)) {
        is StreamChangeResult.SavedForNextStart -> UiResult.Completed("已保存，供下次连接使用")
        is StreamChangeResult.Unsupported -> UiResult.Unavailable(result.reason)
        is StreamChangeResult.Failed -> UiResult.Unavailable(result.reason)
        is StreamChangeResult.Current -> UiResult.Unavailable("保存下次配置返回了无效的当前流结果")
    }
    is UiAction.ChangeCurrentStreamConfiguration -> {
        if (media.state.value.target != action.target || !media.state.value.canPresent)
            UiResult.Unavailable("当前媒体目标已失效")
        else media.streamConfigurations.changeCurrent(action.target, action.value).currentStreamUiResult()
    }
    is UiAction.ChangeRemoteDisplay -> {
        if (media.state.value.target != action.target || !media.state.value.canPresent)
            UiResult.Unavailable("当前媒体目标已失效")
        else when (val result = media.streamConfigurations.changeDisplay(action.target, action.id)) {
            is StreamChangeResult.Current -> when (result.result) {
                is CurrentStreamChangeResult.Applied -> UiResult.Completed("显示器已切换")
                else -> result.currentStreamUiResult()
            }
            else -> result.currentStreamUiResult()
        }
    }
    is UiAction.SendInput -> inputs.send(action)
    is UiAction.SetTheme -> saveTheme(action.mode)
    is UiAction.ToggleFavorite -> { library.toggleFavorite(action.device).join(); library.state.value.notice?.let { UiResult.Unavailable(it.message) } ?: UiResult.Completed("收藏已更新") }
    UiAction.ClearRecent -> { library.clearRecent().join(); library.state.value.notice?.let { UiResult.Unavailable(it.message) } ?: UiResult.Completed("最近连接记录已清除") }
    is UiAction.RemoveRecent -> { library.removeRecent(action.device).join(); library.state.value.notice?.let { UiResult.Unavailable(it.message) } ?: UiResult.Completed("已从最近连接移除") }
    is UiAction.Window -> window.perform(action.action)
    is UiAction.Unsupported -> UiResult.Unavailable("${action.feature}当前尚未接入")
}

private suspend fun UiRuntime.revokeDevice(action: UiAction.RevokeDevice): UiResult = accountGate.withLock {
    if (!action.userConfirmed) return@withLock UiResult.Unavailable("撤销设备需要明确确认")
    val before = accounts.state.first { !it.busy }
    val target = action.target
    if (before.deviceRevocationTarget(target.key, clock() / 1000) != target)
        return@withLock UiResult.Unavailable(DEVICE_REVOCATION_CHANGED)
    accounts.revokeDevice(target.profile.id, target.deviceId)
    val after = accounts.state.first { !it.busy }
    publish()
    target.result(after)
}

private suspend fun UiRuntime.discover(device: SavedDevice, port: String): UiResult = connectionGate.withLock {
    if (state.value.isLocalDevice(device)) return@withLock UiResult.Unavailable("这是本机，请在另一台设备上发起远程协助")
    val current = connections.state.value
    if (current.busy || current.routesBusy || media.state.value.retainsResources) return@withLock UiResult.Unavailable("请先完成或停止当前连接")
    connections.updateRoutes(accounts.state.value, tunnels.state.value)
    connections.selectDevice(device)
    connections.discoverRoutes(device.id, port = port, purpose = SessionPurpose.RemoteControl)
    UiResult.Accepted("正在查询目标的真实候选线路")
}
