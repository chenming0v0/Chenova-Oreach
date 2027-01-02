// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.theme.*

@Composable
internal fun RoutePickModal(state: PhoneUiState, modal: PhoneModal.RoutePick) {
    val c = OreachTheme.colors
    val snapshot = state.snapshot
    val lines = state.lines().filter { it.ok }
    val serverReadings = snapshot.serverProbeReadings()
    BusinessDialog(wide = true, onDismiss = state::pop) {
        DialogTitle("默认线路")
        DialogDesc("连接设备时默认走这条，连接前还能临时换", bottomPadding = 4.dp)
        DialogBody {
            SpinnerOption(state.isAuto(), c.primary, "bolt", "自动选择", "根据实际可用候选推荐", modifier = Modifier.guide(GuideTargetIds.ROUTE_AUTO)) {
                state.submit(modal, UiAction.SelectRoute(null))
            }
            if (lines.isNotEmpty()) snapshot.connection.selectedDevice?.let { Footnote("设备候选 · ${it.name}") }
            listOf(SourceKind.Official, SourceKind.Server, SourceKind.Tailscale).forEach { kind ->
                val needsLogin = kind == SourceKind.Official && !state.officialLoggedIn ||
                    kind == SourceKind.Tailscale && !state.tsLoggedIn
                val items = if (needsLogin) emptyList() else lines.filter { it.src == kind }
                    val id = when (kind) { SourceKind.Official -> GuideTargetIds.ROUTE_OFFICIAL; SourceKind.Server -> GuideTargetIds.ROUTE_SERVER; SourceKind.Tailscale -> GuideTargetIds.ROUTE_TS; else -> null }
                    Column(if (id == null) Modifier else Modifier.guide(id)) {
                        OptGroup(if (kind == SourceKind.Server) "我的服务器" else kind.label, when (kind) {
                            SourceKind.Official -> state.officialAccount.takeIf { state.officialLoggedIn }.orEmpty()
                            SourceKind.Tailscale -> state.tsName.takeIf { state.tsLoggedIn }.orEmpty()
                            else -> state.servers.size.takeIf { it > 0 }?.let { "$it 台" }.orEmpty()
                        })
                        items.forEachIndexed { index, line ->
                            key(line.id) {
                                LineOption(state, line, !state.isAuto() && state.routeId == line.id,
                                    tag = if (state.isAuto() && state.currentLine()?.id == line.id) "自动在用" else null,
                                    modifier = Modifier.prototypeEnter(index, PrototypeEnter.DialogItem)) {
                                    state.submit(modal, UiAction.SelectRoute(line.id))
                                }
                            }
                        }
                        if (kind == SourceKind.Server) {
                            state.servers.filterNot { server -> items.any { it.server?.id == server.id } }.forEach { server ->
                                DialogRow(server.name, if (server.loggedIn) "暂无可用线路" else "未登录", flexibleKey = true)
                            }
                        }
                        if (items.isEmpty()) when {
                            kind == SourceKind.Official && !state.officialLoggedIn -> ActionOption("srv", "未登录", "登录官方账号后查看线路", "去登录") { state.push(PhoneModal.LoginOfficial()) }
                            kind == SourceKind.Tailscale && !state.tsLoggedIn -> ActionOption("srv", "未登录", "登录后可用点对点直连或 DERP 中转", "去登录") { state.push(PhoneModal.LoginTs()) }
                            kind == SourceKind.Server && state.servers.isEmpty() -> ActionOption("plus", "还没有服务器", "粘贴地址和证书指纹即可添加", "添加") { state.push(PhoneModal.AddServer()) }
                            kind == SourceKind.Official -> Footnote("暂无官方线路", Modifier.padding(horizontal = 14.dp))
                            kind == SourceKind.Tailscale -> Footnote("暂无 Tailscale 线路", Modifier.padding(horizontal = 14.dp))
                            else -> Unit
                        }
                    }
            }
            if (lines.isEmpty()) Footnote(defaultRouteEmptyReason(state.identities().isNotEmpty()))
            OptGroup("服务器 HTTPS 测速", "")
            if (serverReadings.isEmpty()) Footnote("重新测速只测到服务器的耗时")
            else serverReadings.forEach { (name, reading) -> DialogRow(name, reading, flexibleKey = true) }
            ModalStatus(state, modal)
        }
        DialogButtons {
            PhoneButton(if (modal.measuring) "测速中…" else "重新测速", Modifier.weight(1f), primary = false,
                enabled = !modal.measuring && !modal.pending && state.snapshot.account.profiles.isNotEmpty()) {
                modal.measuring = true
                modal.error = null
                state.perform(UiAction.MeasureServers) { result ->
                    modal.measuring = false
                    when (result) {
                        is UiResult.Completed -> state.toast(result.message)
                        is UiResult.Unavailable -> modal.error = result.reason
                        is UiResult.Accepted -> Unit
                    }
                }
            }
            PhoneButton("完成", Modifier.weight(1f), onClick = state::pop)
        }
    }
}

@Composable
internal fun PhoneRouteButtons(enabled: Boolean, cancel: () -> Unit, connect: () -> Unit) {
    DialogButtons {
        PhoneButton("取消", Modifier.weight(1f), primary = false, onClick = cancel)
        PhoneButton("连接", Modifier.weight(1f).guide(GuideTargetIds.PICK_CONNECT), enabled = enabled, onClick = connect)
    }
}

@Composable
internal fun ConnectRouteModal(state: PhoneUiState, modal: PhoneModal.ConnectRoute) {
    val target = state.resolveDevice(modal.deviceId)?.takeIf { modal.target?.sameRecord(it) != false }
    val snapshot = state.snapshot
    val candidates = target?.let { snapshot.phoneRoutesFor(it) }.orEmpty()
    val lines = state.lines().filter { line -> candidates.any { it.id == line.id } }
    val availableIds = lines.filter { it.ok }.map { it.id }
    val busy = snapshot.connection.routesBusy || modal.pending
    val selectionExpired = modal.pick != null && modal.pick !in availableIds
    val routesExpired = candidates.any { route -> route.expiresAt?.let { it <= snapshot.nowMillis } == true }
    val fastest = snapshot.fastestCandidate(availableIds)
    LaunchedEffect(modal, availableIds, snapshot.connection.routesBusy, modal.pending) {
        if (!snapshot.connection.routesBusy && !modal.pending && (modal.pick == null || selectionExpired)) {
            modal.pick = state.defaultPick(modal.deviceId) ?: fastest ?: availableIds.firstOrNull()
        }
    }
    BusinessDialog(wide = true, onDismiss = state::pop) {
        DialogTitle("${modal.mode.label} · 选择线路")
        DialogDesc(target?.let { "${it.name} · 当前来源 ${snapshot.phoneSourceLabel(it.profileId)}" } ?: "设备已不可用", bottomPadding = 4.dp)
        DialogBody {
            if (busy) Box(Modifier.fillMaxWidth().guide(GuideTargetIds.PICK_LOADING)) { WaitingBox("正在查询可用线路…") }
            Column(if (!busy && availableIds.isNotEmpty()) Modifier.guide(GuideTargetIds.PICK_GROUP) else Modifier) {
                lines.forEachIndexed { index, line ->
                    key(line.id) {
                        val selected = line.ok && modal.pick == line.id
                        LineOption(state, line, selected, tag = "最快".takeIf { line.id == fastest }, tagColor = OreachTheme.colors.good,
                            modifier = (if (selected && !busy) Modifier.guide(GuideTargetIds.PICK_SELECTED) else Modifier)
                                .prototypeEnter(index, PrototypeEnter.DialogItem)) { modal.pick = line.id }
                    }
                }
            }
            if (availableIds.isEmpty() && !busy) {
                Column(Modifier.fillMaxWidth().guide(GuideTargetIds.PICK_EMPTY)) {
                    Footnote(when {
                        snapshot.media.retainsResources -> "请先结束当前会话"
                        routesExpired -> "线路已过期，请重新查询"
                        else -> "暂无可用线路"
                    }, center = true)
                    if (target != null && !snapshot.media.retainsResources) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            DialogLink("重新查询") { state.queryConnectRoutes(modal, target) }
                        }
                    }
                }
            }
            ErrorText(modal.error ?: snapshot.connection.routeNotice?.message)
        }
        PhoneRouteButtons(!modal.pending && target != null && snapshot.phoneCanConnect(target, modal.pick), state::pop) {
            val line = lines.firstOrNull { it.id == modal.pick }
            if (state.top() === modal && !modal.pending && !modal.closing && target != null && line != null &&
                state.snapshot.phoneCanConnect(target, line.id)) {
                state.startConnect(target.name, target.trustKey, mode = modal.mode, line = line)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DeviceInfoModal(state: PhoneUiState, modal: PhoneModal.DeviceInfo) {
    val c = OreachTheme.colors
    val device = state.devices.singleOrNull { it.id == modal.deviceId && !it.local }
    val saved = device?.let { state.resolveDevice(it.id) }
    val canRevoke = saved != null && state.snapshot.deviceRevocationTarget(saved.trustKey) != null
    val platform = when (device?.platform) { "windows" -> "Windows"; "android" -> "Android"; else -> "系统未提供" }
    BusinessDialog(onDismiss = state::pop) {
        DialogTitle(device?.name ?: saved?.name ?: "设备不可用")
        DialogDesc(if (device == null) platform else "$platform · ${if (device.online) "在线" else device.seen ?: "离线"}")
        DialogBody {
            if (device != null && saved != null) {
                val address = state.snapshot.tailnetAddress(saved.id, saved.profileId)
                if (saved.profileId != TAILSCALE_IDENTITY || address == null) DialogRow("设备 ID", saved.id)
                if (address != null) DialogRow("Tailnet IP", address)
                val keys = state.boundKeys(device)
                DialogSection("设备来源 ${keys.size}")
                keys.forEach { key ->
                    FlowRow(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically) {
                        PhoneDeviceSourceTag(state.snapshot, key)
                        PText(state.accountName(key).ifBlank { "未登录" }, PhoneType.body)
                    }
                }
            }
            ModalStatus(state, modal)
        }
        DialogButtons {
            if (saved != null) PhoneButton("重命名", Modifier.weight(1f), primary = false) {
                if (state.top() !== modal || state.resolveDevice(modal.deviceId)?.sameRecord(saved) != true) return@PhoneButton
                if (saved.profileId != null && saved.profileId != TAILSCALE_IDENTITY) state.push(PhoneModal.RenameDevice(saved.profileId, saved.id, saved.name))
                else state.toast("请在设备或 Tailnet 管理端更改名称")
            }
            PhoneButton("完成", Modifier.weight(1f), onClick = state::pop)
        }
        if (saved != null && canRevoke) {
            DialogButtons(top = 12.dp) {
                PhoneButton(
                    "删除设备",
                    Modifier.weight(1f),
                    background = c.poor.copy(alpha = 0.14f),
                    textColor = c.poor,
                ) {
                    if (state.top() !== modal || state.resolveDevice(modal.deviceId)?.sameRecord(saved) != true) return@PhoneButton
                    state.requestDeviceRevocation(saved.trustKey)
                }
            }
        }
    }
}

@Composable
internal fun RenameDeviceModal(state: PhoneUiState, modal: PhoneModal.RenameDevice) {
    val profile = modal.profileId?.let { id -> state.snapshot.account.profiles.firstOrNull { it.id == id } }
    BusinessDialog(onDismiss = state::pop) {
        DialogTitle("重命名设备")
        DialogDesc(profile?.let { "${it.name} · 服务端设备名称" } ?: "账号来源不可用")
        DialogBody {
            FieldBlock("设备名称") { PhoneTextField(modal.name, { if (!modal.pending) modal.name = it }, "最多64个字符") }
            ModalStatus(state, modal)
        }
        DialogButtons {
            PhoneButton("取消", Modifier.weight(1f), primary = false, onClick = state::pop)
            PhoneButton("保存", Modifier.weight(1f), enabled = !modal.pending && profile != null) {
                val profileId = modal.profileId
                if (profileId == null || modal.name.isBlank()) modal.error = "请输入设备名称并确认账号来源"
                else state.submit(modal, UiAction.RenameDevice(profileId, modal.deviceId, modal.name, userConfirmed = true)) {
                    state.pop(); state.toast("设备名称已更新")
                }
            }
        }
    }
}

@Composable
internal fun ConnectModal(state: PhoneUiState, modal: PhoneModal.Connect) {
    val snapshot = state.snapshot
    val colors = OreachTheme.colors
    val error = snapshot.phoneConnectError(modal.error, modal.accountDevice)
    BusinessDialog(onDismiss = state::pop) {
        DialogTitle(if (modal.cancelling) "正在停止连接" else if (snapshot.streaming) "已连接" else if (modal.fail) "连接失败" else "正在连接")
        DialogDesc("${modal.targetName} · 经 ${modal.path.name}（${modal.path.label}）")
        DialogBody {
            Column(Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 10.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                modal.pathHint?.let { PText(it, PhoneType.caption, colors.onSurface2) }
                modal.path.stages.forEachIndexed { index, label ->
                    val done = snapshot.streaming || index < modal.stage
                    val failed = modal.fail && index == modal.stage
                    val running = !modal.fail && !snapshot.streaming && index == modal.stage
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        StageDot(done, failed, running)
                        PText(if (index == modal.path.stages.lastIndex) modal.mode.last else label, PhoneType.body,
                            when { failed -> colors.poor; done || running -> colors.onSurface; else -> colors.onSurface3 })
                    }
                }
            }
            if (modal.fail && error != null) NoticeBox(error, warn = true, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 14.dp))
            else ErrorText(error)
            if (modal.fail && modal.path.src == SourceKind.Official) {
                Footnote("官方线路只打洞，不提供中转；如需中转，可尝试支持中继的自有服务器或 Tailscale。")
            }
            if (modal.pending) WaitingBox(if (modal.cancelling) "正在停止连接并释放媒体资源…" else "正在停止旧会话并重新查询…")
        }
        DialogButtons {
            PhoneButton(if (snapshot.streaming) "断开" else if (modal.fail) "关闭" else "取消", Modifier.weight(1f), primary = false, onClick = state::pop)
            if (modal.fail && modal.target?.let { state.resolveDevice(it.trustKey)?.sameRecord(it) } == true) {
                val notice = snapshot.media.notice ?: snapshot.connection.notice
                val retryLabel = when (notice?.takeIf { it.message == error }?.code) {
                    "route_expired", "authorization_expired", "session_expired" -> "重新查询线路"
                    else -> "切换线路"
                }
                PhoneButton(retryLabel, Modifier.weight(1f), enabled = !modal.pending) {
                    if (state.top() === modal) state.failSwitch(modal.deviceId, modal.mode)
                }
            }
        }
    }
}

/** 正常回收产生的连接取消提示不能覆盖媒体启动的实际失败。 */
internal fun UiSnapshot.phoneConnectError(actionError: String? = null, accountDevice: Boolean = false): String? =
    actionError ?: media.notice?.message ?: if (accountDevice) deviceConnectionFailure() else connection.notice?.message
