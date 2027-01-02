// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
    is UiAction.RenameTailscale -> tunnelOperation { tunnels.renameSelf(action.hostname) }
    is UiAction.IssueAssistCode -> connectionGate.withLock { changeAssistance(action) }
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
        currentDeviceSnapshot().isLocalDevice(action.device) -> UiResult.Unavailable(noticeForCode("self_target").message, "self_target")
        action.device.profileId == TAILSCALE_IDENTITY -> tunnelOperation { tunnels.ping(action.device.id) }
        connections.state.value.phase == LinkPhase.Connected && connections.state.value.authenticatedPeer?.device?.sameRecord(action.device) == true -> {
            connections.probe("oreach-rtt")
            UiResult.Accepted("正在测量到设备的加密 RTT")
        }
        else -> UiResult.Unavailable("此设备当前没有可测量的加密会话；可刷新候选线路查看后端测量")
    }
    is UiAction.ConnectDevice -> openDeviceConnection(action)
    is UiAction.Connect -> connectionGate.withLock { connectSelected(action) }
    is UiAction.Assist -> connectionGate.withLock {
        val snapshot = currentDeviceSnapshot()
        val profile = snapshot.account.controls[action.profileId]
        if (profile == null || action.owner != profile.assistOwner() || snapshot.assistanceProfiles().none { it.id == action.profileId })
            return@withLock UiResult.Unavailable(ASSIST_LOGIN_MESSAGE)
        if (!connections.state.value.canStart || media.state.value.retainsResources) return@withLock UiResult.Unavailable("请先结束当前连接")
        if (!media.available(MediaRole.Client)) return@withLock UiResult.Unavailable(media.state.value.platform.clientReason)
        if (!action.assistId.matches(Regex("[0-9]{9}")) || !validAssistCode(action.deviceCode))
            return@withLock UiResult.Unavailable("请填写九位设备 ID 和设备验证码")
        if (snapshot.isOwnedDevice(SavedDevice(action.assistId, "", action.profileId)))
            return@withLock UiResult.Unavailable(OWN_DEVICE_MESSAGE)
        if (action.verifyOnly) {
            connections.verifyAssistCode(profile, action.assistId, action.deviceCode)
            return@withLock UiResult.Completed("验证通过")
        }
        sessionMode = UiSessionMode.Control
        media.prepareNextStart()
        connections.assist(profile, action.assistId, action.deviceCode, action.routeProfileId)
        UiResult.Accepted("正在连接伙伴设备")
    }
    UiAction.Stop -> {
        pendingConnection = null
        deviceConnectionJob?.cancel()
        deviceConnectionJob = null
        connections.disconnect()
        UiResult.Accepted("正在停止连接并释放媒体资源")
    }
    is UiAction.PrepareReconnect -> prepareReconnect(action)
    is UiAction.SetInputEnabled -> when {
        action.enabled && currentDeviceSnapshot().mediaClientIsLocal -> UiResult.Unavailable(noticeForCode("self_target").message, "self_target")
        action.enabled && sessionMode == UiSessionMode.View -> UiResult.Unavailable("观看模式不允许发送输入")
        sessionMode == UiSessionMode.View -> UiResult.Completed("观看模式已关闭输入")
        !media.state.value.canControl || !media.state.value.platform.inputAvailable -> UiResult.Unavailable("当前会话输入不可用")
        else -> { media.setInputEnabled(action.enabled); UiResult.Accepted() }
    }
    is UiAction.SetVolume -> if (!media.state.value.canPresent || !media.state.value.platform.volumeAvailable || action.percent !in 0..100)
        UiResult.Unavailable("当前平台不支持此音量操作") else { media.setVolume(action.percent); UiResult.Accepted() }
    is UiAction.SetFullscreen -> if (!media.state.value.canPresent || !media.state.value.platform.fullscreenAvailable)
        UiResult.Unavailable("当前平台不支持全屏切换") else { media.setFullscreen(action.enabled); UiResult.Accepted() }
    is UiAction.SaveNextStreamConfiguration -> when (val result = media.streamConfigurations.saveNextStart(action.value, action.deviceKey)) {
        is StreamChangeResult.SavedForNextStart -> UiResult.Completed("已保存，供下次连接使用")
        is StreamChangeResult.Unsupported -> UiResult.Unavailable(result.reason)
        is StreamChangeResult.Failed -> UiResult.Unavailable(result.reason)
        StreamChangeResult.AppliedInPlace, is StreamChangeResult.Current -> UiResult.Unavailable("保存下次配置返回了无效的当前流结果")
    }
    is UiAction.ChangeCurrentStreamConfiguration -> {
        val state = media.state.value
        when {
            state.target != action.target || state.stopping -> UiResult.Unavailable("当前媒体目标已失效")
            state.canPresent -> media.streamConfigurations.applyPreference(action.target, action.value).currentStreamUiResult()
            state.phase == MediaPhase.WaitingForFrame -> media.streamConfigurations.changeWaitingBitrate(action.target, action.value).currentStreamUiResult()
            else -> UiResult.Unavailable("当前画面仍在准备中")
        }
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
    is UiAction.SetHostProtection -> protection.setEnabled(action.enabled)
    is UiAction.ToggleFavorite -> updateFavorite(action)
    UiAction.ClearRecent -> {
        val snapshot = currentDeviceSnapshot()
        library.clearRecent { snapshot.matchesPartnerOwner(it) && !snapshot.isOwnedDevice(it) }.join()
        library.state.value.notice?.let { UiResult.Unavailable(it.message) } ?: UiResult.Completed("最近连接记录已清除")
    }
    is UiAction.RemoveRecent -> {
        val record = currentDeviceSnapshot().recentDevices().singleOrNull {
            it.sameRecord(action.device) && it.lastConnectedAt == action.device.lastConnectedAt
        }
        if (record == null) UiResult.Unavailable("最近连接记录已变化，请重新选择", "source_mismatch")
        else {
            library.removeRecent(record).join()
            library.state.value.notice?.let { UiResult.Unavailable(it.message) } ?: UiResult.Completed("已从最近连接移除")
        }
    }
    is UiAction.Window -> window.perform(action.action)
    is UiAction.Unsupported -> UiResult.Unavailable("${action.feature}当前尚未接入")
}

private suspend fun UiRuntime.updateFavorite(action: UiAction.ToggleFavorite): UiResult {
    val snapshot = currentDeviceSnapshot()
    if (!snapshot.matchesPartnerOwner(action.device)) return UiResult.Unavailable(ASSIST_LOGIN_MESSAGE)
    if (snapshot.isOwnedDevice(action.device) || snapshot.isOwnedDevice(action.device.partnerRecord()))
        return UiResult.Unavailable(OWN_DEVICE_MESSAGE)
    if (action.device.favorite && snapshot.partnerFavorites().none { it.sameRecord(action.device) })
        return UiResult.Unavailable("收藏记录已变化，请重新选择", "source_mismatch")
    val control = snapshot.account.controls[action.device.profileId]
    val device = if ((!action.device.favorite || action.save) && action.device.id.matches(Regex("[0-9]{9}"))) {
        if (control == null || snapshot.assistanceProfiles().none { it.id == action.device.profileId })
            return UiResult.Unavailable(ASSIST_LOGIN_MESSAGE)
        action.device.copy(ownerAccount = control.accountId, ownerInstance = control.instanceId)
    } else action.device
    if (action.save) library.saveFavorite(device).join() else library.toggleFavorite(device).join()
    return library.state.value.notice?.let { UiResult.Unavailable(it.message) } ?: UiResult.Completed("收藏已更新")
}

private suspend fun UiRuntime.changeAssistance(action: UiAction.IssueAssistCode): UiResult {
    if (protection.active) return UiResult.Unavailable(HOST_PROTECTION_MESSAGE, "host_protected")
    val profile = accounts.state.value.assistHostFor(action, clock() / 1000)
        ?: return noticeForCode("identity_changed").assistHostFailure()
    try {
        // 关闭不依赖监听窗口或屏幕共享能力，避免租约到期后无法撤销。
        if (action.disable) {
            connections.disableAssistance(profile)
            return UiResult.Completed("已关闭协助")
        }
        if (!profile.listeningAt(clock() / 1000)) return noticeForCode("device_offline").assistHostFailure()
        if (!media.available(MediaRole.Host))
            return UiResult.Unavailable(media.platformState.hostReason.ifBlank { "本机屏幕共享尚未就绪。" }, "unsupported")
        val invitation = connections.issueAssistCode(profile, action.custom, action.customOnly)
        // 账号刷新可与网络请求并行，返回时仅向同一登记身份发布凭证。
        val current = accounts.state.value.assistHostFor(action, clock() / 1000)
        if (current == null || current.expiresAt != profile.expiresAt || !current.usableAt(clock() / 1000))
            return noticeForCode("identity_changed").assistHostFailure()
        invitation.assistId?.let { localAssistIds[profile.assistOwner()] = it }
        return UiResult.Completed("验证码已生成", assistCode = invitation)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        val notice = noticeFor(error)
        // 仅凭据被明确拒绝时刷新原登记。签发和关闭都不重放，也不为 404 重新登记设备。
        if (notice.code == "unauthorized") scope.launch {
            accountOperation {
                val current = accounts.state.value.assistHostFor(action, clock() / 1000)
                if (current?.expiresAt == profile.expiresAt) accounts.refreshControls(profile.profileId)
            }
        }
        return notice.assistHostFailure()
    }
}

internal fun AccountState.assistHostFor(action: UiAction.IssueAssistCode, now: Long): ControlProfile? =
    controls[action.profileId]?.takeIf { profile ->
        action.profileId == profile.profileId && action.owner == profile.assistOwner() &&
            (action.registrationExpiresAt == null || action.registrationExpiresAt == profile.expiresAt) &&
            profile.source != IdentitySource.Tailscale && profile.profileId !in pausedProfileIds &&
            identities.any { it.id == profile.profileId && it.source == profile.source &&
                it.accountId == profile.accountId && it.validAt(now) }
    }

internal fun Notice.assistHostFailure(): UiResult.Unavailable {
    // 协助接口的 404 可能仍被归类为通用 not_found，此时并无远控会话。
    val failure = if (code == "not_found") noticeForCode("assistance_unavailable") else this
    val reason = when (failure.code) {
        "identity_changed", "source_mismatch" -> "本机登录身份已变化，请刷新设备状态。"
        "unauthorized" -> "本机登记已失效，请刷新设备状态，必要时重新登录。"
        "device_offline", "state_conflict" -> "本机暂时无法接收协助，请刷新设备状态后重试。"
        "invalid_input" -> "协助请求无效，请检查验证码格式和客户端版本。"
        "timeout" -> "协助请求超时，请检查本机与服务器的网络连接。"
        else -> failure.message
    }
    return UiResult.Unavailable(reason, failure.code)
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

/** 旧弹窗不能断开另一个目标，也不能在等待释放期间覆盖新会话的控制模式。 */
private suspend fun UiRuntime.prepareReconnect(action: UiAction.PrepareReconnect): UiResult {
    targetProblem(action.device)?.let { return it }
    val link = connections.state.value
    val auth = media.state.value.authorization
    if (deviceConnectionJob?.isActive == true || pendingConnection?.device?.sameRecord(action.device) == false ||
        (auth != null && (auth.role != MediaRole.Client || auth.targetDevice().trustKey != action.device.trustKey)) ||
        (link.phase != LinkPhase.Idle && link.selectedDevice?.sameRecord(action.device) != true))
        return UiResult.Unavailable("目标已变化，请重新选择设备", "state_conflict")
    pendingConnection = null
    connections.disconnect()
    val generation = connections.generation
    val released = withTimeoutOrNull(30_000) {
        connections.state.first { !it.busy && it.phase != LinkPhase.Stopping }
        media.state.first { !it.retainsResources || (!it.stopBusy && it.notice != null) }
    }
    if (released == null || connections.state.value.phase != LinkPhase.Idle || media.state.value.retainsResources)
        return UiResult.Unavailable("旧会话尚未释放，请重试停止")
    return discover(action.device, "", generation).also { if (it is UiResult.Accepted) sessionMode = action.mode }
}

private suspend fun UiRuntime.discover(device: SavedDevice, port: String, generation: Int? = null): UiResult = connectionGate.withLock {
    if (generation != null && (generation != connections.generation || pendingConnection != null))
        return@withLock UiResult.Unavailable("目标已变化，请重新选择设备", "state_conflict")
    targetProblem(device)?.let { return@withLock it }
    connections.updateRoutes(accounts.state.value, tunnels.state.value)
    val current = connections.state.value
    if (current.busy || current.routesBusy || media.state.value.retainsResources) return@withLock UiResult.Unavailable("请先完成或停止当前连接")
    connections.selectDevice(device)
    connections.discoverRoutes(device.id, port = port, purpose = SessionPurpose.RemoteControl)
    UiResult.Accepted("正在查询目标的真实候选线路")
}
