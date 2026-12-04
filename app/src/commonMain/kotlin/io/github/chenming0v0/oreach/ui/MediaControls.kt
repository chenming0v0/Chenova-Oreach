// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.*
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayDialog

/** 平台在稳定位置挂载真实Canvas/Surface；窗口与权限对象始终由平台port持有。 */
typealias MediaContent = @Composable (MediaUiState, Modifier) -> Unit

@Composable
internal fun MediaRequestCard(state: ConnectionState, store: ConnectionStore, draft: ConnectionDraft, media: MediaUiState, now: Long) {
    var confirmation by remember { mutableStateOf<ConnectionRoute?>(null) }
    val route = state.routes.effective(draft.targetDeviceId.trim(), now)
    LaunchedEffect(route?.id, state.routeTarget, state.phase) {
        if (confirmation?.id != route?.id || state.phase != LinkPhase.Idle) confirmation = null
    }
    Section("远程控制伙伴设备") {
        Input("伙伴的设备 ID", draft.targetDeviceId, { draft.targetDeviceId = it; store.invalidateRoutes() },
            enabled = !state.busy && state.selectedDevice == null && !media.retainsResources)
        state.selectedDevice?.let { device ->
            Hint("${device.name} · ${device.profileId ?: "手动设备"}")
            Action("选择其他设备", enabled = !state.busy && !media.retainsResources) { store.selectDevice(null); draft.targetDeviceId = "" }
        }
        state.deviceChoices.forEach { device ->
            Action("选择 ${device.name} · ${device.profileId}", enabled = !state.busy) { store.selectDevice(device) }
        }
        Hint("先选择真实线路，再向伙伴申请画面、声音与输入控制。对方批准后，还需完成系统权限和媒体配对。")
        if (!media.platform.clientAvailable) Hint(media.platform.clientReason)
        if (state.phase == LinkPhase.Failed && !media.retainsResources) Action("清理失败连接并重新申请") { store.disconnect() }
        Action(if (state.routesBusy) "正在查询媒体线路" else "查询 / 刷新远控线路",
            enabled = !state.busy && !state.routesBusy && draft.targetDeviceId.isNotBlank() && state.deviceChoices.isEmpty()) {
            store.discoverRoutes(draft.targetDeviceId, port = draft.tailnetMediaPort, purpose = SessionPurpose.RemoteControl)
        }
        NoticeCard(state.routeNotice)
        if (state.selectedDevice?.profileId == TAILSCALE_IDENTITY || state.routes.routes.any { it.source == RouteSource.Tailscale }) {
            Input("TS 媒体批准端口", draft.tailnetMediaPort, { draft.tailnetMediaPort = it; store.invalidateRoutes() }, enabled = !state.busy && !media.retainsResources)
            Hint("使用真实 Tailnet 身份申请；伙伴需在远程协助页开启同端口监听并明确批准。默认端口 $TAILNET_MEDIA_PORT。")
        }
        Action("请求远程控制", primary = true, enabled = state.canStart && !media.retainsResources && media.platform.clientAvailable &&
            state.routeTarget == draft.targetDeviceId.trim() && route?.grant == SessionPurpose.RemoteControl.wire) { confirmation = route }
    }
    OverlayDialog(show = confirmation != null, title = "确认请求远程控制", onDismissRequest = { confirmation = null }) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            confirmation?.let { selected ->
                Text(if (selected.source == RouteSource.Tailscale) selected.name else state.selectedDevice?.name ?: selected.name)
                SelectableValue(if (selected.source == RouteSource.Tailscale) "Tailnet stable peer ID" else "伙伴设备", selected.targetDeviceId.orEmpty())
                Hint("线路：${selected.name} · ${selected.source.label}")
                Hint("请求查看远程画面、播放可用声音，并通过已授权输入操作设备。伙伴可拒绝或随时停止。")
                val valid = state.canStart && !media.retainsResources && route?.id == selected.id &&
                    selected.targetDeviceId == draft.targetDeviceId.trim() && selected.usableAt(kotlin.time.Clock.System.now().toEpochMilliseconds())
                Action("确认并发送远控请求", primary = true, enabled = valid) {
                    store.connectTarget(selected.targetDeviceId.orEmpty(), SessionPurpose.RemoteControl, userConfirmed = true, expectedRouteId = selected.id)
                    confirmation = null
                }
                if (!valid) Hint("设备或线路已变化，请关闭后重新选线。")
                Action("取消") { confirmation = null }
            }
        }
    }
}

@Composable
internal fun MediaSessionPanel(state: MediaUiState, store: MediaStore, content: MediaContent? = null) {
    if (!state.retainsResources && state.phase == MediaPhase.Idle) return
    Section("远控 · ${state.phase.label}") {
        state.authorization?.let { auth ->
            Hint(if (auth.role == MediaRole.Host) "被控端 · 共享本机屏幕" else "控制端 · 查看伙伴设备")
            if (auth.source == MediaAuthorizationSource.Tailscale) Hint("真实 Tailnet · ${auth.tailnet?.peerName.orEmpty()}")
            SelectableValue(if (auth.source == MediaAuthorizationSource.Tailscale) "Tailnet stable peer ID" else "已认证伙伴", auth.peerDeviceId)
            Hint("授权会话：${auth.sessionId}")
            if (state.phase in listOf(MediaPhase.Authorized, MediaPhase.AwaitingPermission)) Hint("授权已建立，正在准备媒体。")
            state.platform.permissionHint?.let { Hint(it) }
            if (auth.role == MediaRole.Client && content != null) Box(Modifier.fillMaxWidth().height(240.dp)) {
                content(state, Modifier.fillMaxWidth().height(240.dp))
            }
            if (state.phase == MediaPhase.Pairing) {
                Hint(if (state.paired) "配对验证已完成" else "正在进行配对验证，PIN 提交成功后仍需等待验证完成。")
                val pin = state.platform.pairingPin
                if (!state.stopping && state.platform.pairingSessionId == auth.sessionId && !state.platform.pairingAttemptId.isNullOrBlank() &&
                    pin != null && Regex("[0-9]{4}").matches(pin)) {
                    var reveal by remember(auth.sessionId, state.platform.pairingAttemptId) { mutableStateOf(false) }
                    Action(if (reveal) "隐藏本次配对 PIN" else "查看本次配对 PIN") { reveal = !reveal }
                    if (reveal) SelectableValue("本次配对 PIN", pin)
                }
            }
            if (state.phase == MediaPhase.Streaming) Text("已呈现 ${state.framesPresented} 帧 · 音频已播放 ${state.audioFramesPlayed} 帧")
            if (auth.role == MediaRole.Client) {
                Action(if (state.platform.volume > 0) "静音" else "恢复音量", enabled = state.canControl && state.platform.volumeAvailable) {
                    store.setVolume(if (state.platform.volume > 0) 0 else 100)
                }
                Action("音量 ${state.platform.volume}% · 增加 10%", enabled = state.canControl && state.platform.volumeAvailable && state.platform.volume < 100) {
                    store.setVolume((state.platform.volume + 10).coerceAtMost(100))
                }
                Action("降低音量 10%", enabled = state.canControl && state.platform.volumeAvailable && state.platform.volume > 0) {
                    store.setVolume((state.platform.volume - 10).coerceAtLeast(0))
                }
                Action(if (state.platform.inputEnabled) "关闭远程输入" else "开启远程输入", enabled = state.canControl && state.platform.inputAvailable) {
                    store.setInputEnabled(!state.platform.inputEnabled)
                }
                Action(if (state.platform.fullscreen) "退出全屏" else "全屏查看", enabled = state.canControl && state.platform.fullscreenAvailable) {
                    store.setFullscreen(!state.platform.fullscreen)
                }
            }
            Action(if (state.stopBusy) "正在回收资源" else if (state.stopping) "重试停止并回收" else "取消 / 停止远控",
                enabled = !state.stopBusy) { store.stop() }
            if (state.stopping) Hint("正在等待媒体线程和回调退出，资源回收完成后可重新申请。")
        }
        if (!state.retainsResources) Hint("回收完成，可重新选线并明确申请下一次远控。")
        NoticeCard(state.notice)
    }
}

@Composable
internal fun MediaNavigationStatus(connection: ConnectionState, connections: ConnectionStore, account: AccountState,
    media: MediaUiState, tailnet: TailnetApprovalState, now: Long, onAssistance: () -> Unit) {
    val pending = account.controls.values.sumOf { profile -> profile.sessions.count {
        it.state == "pending" && it.grant == SessionPurpose.RemoteControl.wire && it.target.deviceId == profile.deviceId && it.activeAt(account.now)
    } } + tailnet.sessions.count { it.canDecide(now / 1000) }
    val requesting = connection.purpose == SessionPurpose.RemoteControl && connection.phase == LinkPhase.Connecting
    if (pending == 0 && !requesting) return
    FeatureCard(onClick = onAssistance) {
        if (pending > 0) {
            Text("收到 $pending 个远控请求")
            Action("核对伙伴身份与用途", onClick = onAssistance)
        }
        if (requesting && !media.retainsResources) {
            Text("控制端 · 等待伙伴批准")
            Hint(connection.activity ?: "正在建立加密授权，尚未开始传输画面。")
            Action("取消远控申请") { connections.disconnect() }
        }
    }
}
