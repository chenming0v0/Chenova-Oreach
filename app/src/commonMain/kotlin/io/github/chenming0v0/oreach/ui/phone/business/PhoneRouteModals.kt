// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.guide.GuideTargetIds
import io.github.chenming0v0.oreach.ui.session.PreconnectStreamConfiguration
import io.github.chenming0v0.oreach.ui.theme.*

@Composable
internal fun RoutePickModal(state: PhoneUiState) {
    val c = OreachTheme.colors
    val modal = LocalPhoneModal.current.modal
    val target = state.snapshot.connection.selectedDevice
    BusinessDialog(wide = true, onDismiss = state::pop) {
        DialogTitle("默认线路")
        DialogDesc(if (state.snapshot.media.retainsResources) "选择只用于下次连接，立即切换需先断开再确认。" else "线路对应当前目标，连接前仍需确认。")
        DialogBody {
            SpinnerOption(state.isAuto(), c.primary, "bolt", "自动选择", "根据实际可用候选推荐", modifier = Modifier.guide(GuideTargetIds.ROUTE_AUTO)) {
                state.submit(modal, UiAction.SelectRoute(null))
            }
            if (target == null) Footnote("先在设备页选择目标，再查询候选线路", center = true)
            listOf(SourceKind.Official, SourceKind.Server, SourceKind.Tailscale, SourceKind.None).forEach { kind ->
                val items = state.lines().filter { it.src == kind }
                if (kind != SourceKind.None || items.isNotEmpty()) {
                    val id = when (kind) { SourceKind.Official -> GuideTargetIds.ROUTE_OFFICIAL; SourceKind.Server -> GuideTargetIds.ROUTE_SERVER; SourceKind.Tailscale -> GuideTargetIds.ROUTE_TS; else -> null }
                    Column(if (id == null) Modifier else Modifier.guide(id)) {
                        OptGroup(if (kind == SourceKind.None) "直连" else kind.label, "")
                        items.forEachIndexed { index, line ->
                            key(line.id) {
                                LineOption(state, line, !state.isAuto() && state.routeId == line.id,
                                    tag = if (state.isAuto() && state.currentLine()?.id == line.id) "推荐" else null,
                                    modifier = Modifier.prototypeEnter(index, PrototypeEnter.DialogItem)) {
                                    state.submit(modal, UiAction.SelectRoute(line.id))
                                }
                            }
                        }
                        if (items.isEmpty()) ActionOption("srv", "暂无目标候选", "登录状态与候选线路分别显示", "管理登录") {
                            when (kind) {
                                SourceKind.Official -> state.push(if (state.officialLoggedIn) PhoneModal.OfficialDetail() else PhoneModal.LoginOfficial())
                                SourceKind.Tailscale -> state.push(if (state.tsLoggedIn) PhoneModal.TsDetail() else PhoneModal.LoginTs())
                                else -> { state.closeAll(); state.selectTab(PhoneTab.Servers) }
                            }
                        }
                    }
                }
            }
            ModalStatus(state, modal)
            ErrorText(state.snapshot.connection.routeNotice?.message)
        }
        DialogButtons {
            PhoneButton("重新测速", Modifier.weight(1f), primary = false, enabled = !state.measuring && !modal.pending) {
                if (target != null) state.submit(modal, UiAction.MeasureDevice(target)) else state.remeasure()
            }
            PhoneButton("完成", Modifier.weight(1f), onClick = state::pop)
        }
        if (target != null && state.snapshot.media.retainsResources) DialogButtons {
            PhoneButton("断开并重新选线", Modifier.weight(1f), primary = false, enabled = !modal.pending) {
                state.failSwitch(target.trustKey, if (state.snapshot.mode == UiSessionMode.View) DeviceMode.View else DeviceMode.Control)
            }
        }
    }
}

@Composable
internal fun ConnectRouteModal(state: PhoneUiState, modal: PhoneModal.ConnectRoute) {
    val target = state.resolveDevice(modal.deviceId)
    val stream = remember(state, modal, target?.trustKey) { state.preconnectStreamConfiguration(target) }
    val snapshot = state.snapshot
    val candidates = target?.let { snapshot.phoneRoutesFor(it) }.orEmpty()
    val lines = state.lines().filter { line -> candidates.any { it.id == line.id } }
    LaunchedEffect(modal, candidates.map { it.id }, snapshot.connection.routesBusy) {
        if (modal.pick == null && !snapshot.connection.routesBusy && !modal.pending) modal.pick = state.defaultPick(modal.deviceId)
    }
    BusinessDialog(wide = true, onDismiss = state::pop) {
        DialogTitle("${modal.mode.label} · 选择线路")
        DialogDesc(target?.let { "${it.name} · ${snapshot.phoneSourceLabel(it.profileId)}" } ?: "设备已不可用")
        DialogBody {
            if (snapshot.connection.routesBusy || modal.pending) WaitingBox("正在查询目标的真实候选线路…")
            lines.groupBy { it.srcKey }.entries.forEachIndexed { groupIndex, (source, group) ->
                Column(if (groupIndex == 0) Modifier.guide(GuideTargetIds.PICK_GROUP) else Modifier) {
                    OptGroup(group.first().src.label.ifEmpty { "直连" }, state.accountName(source))
                    group.forEachIndexed { index, line ->
                        key(line.id) {
                            LineOption(state, line, modal.pick == line.id,
                                modifier = (if (modal.pick == line.id) Modifier.guide(GuideTargetIds.PICK_SELECTED) else Modifier)
                                    .prototypeEnter(index, PrototypeEnter.DialogItem)) { modal.pick = line.id }
                        }
                    }
                }
            }
            if (lines.isEmpty() && !snapshot.connection.routesBusy && !modal.pending) Footnote("暂无可用候选，请检查来源登录、设备许可或重新查询", center = true)
            if (snapshot.media.retainsResources) Footnote("已有会话正在使用，需断开并重新确认候选", center = true)
            ErrorText(modal.error ?: snapshot.connection.routeNotice?.message)
            PreconnectStreamConfiguration(stream, enabled = !modal.pending)
        }
        DialogButtons {
            PhoneButton("取消", Modifier.weight(1f), primary = false, onClick = state::pop)
            PhoneButton("连接", Modifier.weight(1f).guide(GuideTargetIds.PICK_CONNECT),
                enabled = !modal.pending && !stream.busy && target != null && snapshot.phoneCanConnect(target, modal.pick)) {
                val line = lines.firstOrNull { it.id == modal.pick }
                if (target != null && line != null && state.snapshot.phoneCanConnect(target, line.id)) {
                    state.startConnect(target.name, target.trustKey, mode = modal.mode, line = line)
                }
            }
        }
        DialogButtons {
            PhoneButton(if (snapshot.media.retainsResources) "断开并重新选线" else "重新查询", Modifier.weight(1f), primary = false,
                enabled = target != null && !modal.pending && !snapshot.connection.routesBusy) {
                if (target != null) {
                    if (snapshot.media.retainsResources) state.failSwitch(target.trustKey, modal.mode)
                    else { modal.pick = null; state.submit(modal, UiAction.Discover(target)) }
                }
            }
        }
    }
}

@Composable
internal fun DeviceInfoModal(state: PhoneUiState, modal: PhoneModal.DeviceInfo) {
    val device = state.devices.firstOrNull { it.id == modal.deviceId }
    val saved = state.resolveDevice(modal.deviceId)
    val clipboard = LocalClipboardManager.current
    BusinessDialog(onDismiss = state::pop) {
        DialogTitle(device?.name ?: saved?.name ?: "设备不可用")
        DialogDesc(when (device?.platform) { "windows" -> "Windows"; "android" -> "Android"; else -> "系统未提供" })
        DialogBody {
            if (saved != null) {
                DialogRow("设备 ID", saved.id, end = { PhoneIconButton("copy") { clipboard.setText(AnnotatedString(saved.id)); state.toast("设备 ID 已复制") } })
                DialogRow("来源", state.snapshot.phoneSourceLabel(saved.profileId))
                PhoneRow("收藏设备", onClick = { state.submit(modal, UiAction.ToggleFavorite(saved)) }) {
                    PText(if (state.snapshot.library.devices.any { it.trustKey == saved.trustKey && it.favorite }) "已收藏" else "收藏", PhoneType.label)
                }
                if (state.snapshot.deviceRevocationTarget(modal.deviceId) != null) {
                    PhoneRow("删除设备", onClick = { state.requestDeviceRevocation(modal.deviceId) }) {
                        PhoneIcon("trash", 18.dp, OreachTheme.colors.poor)
                    }
                }
            }
            ModalStatus(state, modal)
        }
        DialogButtons {
            if (saved?.profileId != null && saved.profileId != TAILSCALE_IDENTITY) PhoneButton("重命名", Modifier.weight(1f), primary = false) {
                state.push(PhoneModal.RenameDevice(saved.profileId, saved.id, saved.name))
            }
            PhoneButton("完成", Modifier.weight(1f), onClick = state::pop)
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
    val target = modal.deviceId?.let(state::resolveDevice)
    val stream = remember(state, modal, target?.trustKey) { state.preconnectStreamConfiguration(target, inspectCurrentAttempt = true) }
    BusinessDialog(onDismiss = state::pop) {
        DialogTitle(if (modal.cancelling) "正在停止连接" else if (snapshot.streaming) "已连接" else if (modal.fail) "连接失败" else "正在连接")
        DialogDesc("${modal.targetName} · 经 ${modal.path.name}")
        DialogBody {
            Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                modal.path.stages.forEachIndexed { index, label ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        StageDot(snapshot.streaming || index < modal.stage, modal.fail && index == modal.stage, !modal.fail && !snapshot.streaming && index == modal.stage)
                        PText(label, PhoneType.body)
                    }
                }
            }
            DialogRow("实际状态", snapshot.connection.activity ?: snapshot.media.phase.label.takeIf { snapshot.media.authorization != null } ?: snapshot.connection.phase.label)
            ErrorText(snapshot.phoneConnectError(modal.error))
            if (modal.fail) PreconnectStreamConfiguration(stream, failed = true, enabled = !modal.pending)
            if (modal.pending) WaitingBox(if (modal.cancelling) "正在停止连接并释放媒体资源…" else "正在停止旧会话并重新查询…")
        }
        DialogButtons {
            PhoneButton(if (snapshot.streaming) "断开" else "取消", Modifier.weight(1f), primary = false, onClick = state::pop)
            if (modal.fail) PhoneButton("重新选线", Modifier.weight(1f), enabled = !modal.pending && !stream.busy) { state.failSwitch(modal.deviceId, modal.mode) }
        }
    }
}

/** 正常回收产生的连接取消提示不能覆盖媒体启动的实际失败。 */
internal fun UiSnapshot.phoneConnectError(actionError: String? = null): String? =
    actionError ?: media.notice?.message ?: connection.notice?.message
