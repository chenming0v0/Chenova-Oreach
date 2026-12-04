// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.ConnectionState
import io.github.chenming0v0.oreach.domain.ConnectionStore
import io.github.chenming0v0.oreach.domain.LinkPhase
import kotlin.time.Clock
import kotlin.time.Instant
import top.yukonga.miuix.kmp.overlay.OverlayDialog

internal class ConnectionDraft {
    var targetDeviceId by mutableStateOf("")
    var tailscalePort by mutableStateOf("")
    var tailnetMediaPort by mutableStateOf(io.github.chenming0v0.oreach.domain.TAILNET_MEDIA_PORT.toString())
    var tailscaleNetwork by mutableStateOf("udp")
    var invite by mutableStateOf("")
    var advertiseAddress by mutableStateOf("")
    var message by mutableStateOf("hello")
}

@Composable
internal fun ConnectScreen(state: ConnectionState, store: ConnectionStore, draft: ConnectionDraft, wide: Boolean, media: io.github.chenming0v0.oreach.domain.MediaUiState = io.github.chenming0v0.oreach.domain.MediaUiState(), now: Long = Clock.System.now().toEpochMilliseconds()) {
    MediaRequestCard(state, store, draft, media, now)
    if (wide) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        // 为双列保留独立语义边界，读屏与指针定位不会混入另一列的内容。
        Column(Modifier.weight(1f).semantics { contentDescription = "高级诊断区域" }) { InviteInput(state, store, draft) }
        Column(Modifier.weight(1f).semantics { contentDescription = "连接状态区域" }) { SessionPanel(state, store, draft) }
    } else {
        InviteInput(state, store, draft)
        SessionPanel(state, store, draft)
    }
    NoticeCard(state.notice)

}

@Composable
private fun InviteInput(state: ConnectionState, store: ConnectionStore, draft: ConnectionDraft) {
    var advanced by remember { mutableStateOf(false) }
    Action(if (advanced) "收起高级诊断" else "高级 · 邀请与通路诊断") { advanced = !advanced }
    if (!advanced) return
    Section("高级 · 诊断连接") {
        Input("伙伴的设备 ID", draft.targetDeviceId, { draft.targetDeviceId = it; store.invalidateRoutes() },
            enabled = !state.busy && state.selectedDevice == null && state.deviceChoices.isEmpty())
        state.selectedDevice?.let { device ->
            Hint("当前设备记录：${device.name} · ${device.profileId?.let { "服务器 $it" } ?: "手动配对"}")
            Hint(if (device.profileId == io.github.chenming0v0.oreach.domain.TAILSCALE_IDENTITY) "此设备使用真实 Tailnet 身份。" else "连接与监听将核验对应服务器记录中已记住的公钥。")
            Action("改为手动输入其他设备", enabled = !state.busy) { store.selectDevice(null); draft.targetDeviceId = "" }
        }
        state.deviceChoices.forEach { device ->
            Action("选择 ${device.name} · 服务器 ${device.profileId}", enabled = !state.busy) { store.selectDevice(device) }
        }
        if (state.deviceChoices.isNotEmpty()) Hint("此设备 ID 属于多个服务器，请先选择设备记录。")
        Hint("输入设备 ID 查询账号线路；手动邀请也可独立连接。")
        Input("TS 目标服务端口（使用 TS 时必填）", draft.tailscalePort, { draft.tailscalePort = it; store.invalidateRoutes() }, enabled = !state.busy)
        Action("TS 网络：${draft.tailscaleNetwork.uppercase()} · 点击切换", enabled = !state.busy) {
            draft.tailscaleNetwork = if (draft.tailscaleNetwork == "udp") "tcp" else "udp"; store.invalidateRoutes()
        }
        Hint("TS 端口应由伙伴提供；此入口只验证诊断通路，远控使用上方媒体申请。")
        Action(if (state.routesBusy) "正在查询线路" else "查询 / 刷新真实线路", enabled = !state.routesBusy && !state.busy &&
            draft.targetDeviceId.isNotBlank() && state.deviceChoices.isEmpty()) {
            store.discoverRoutes(draft.targetDeviceId, draft.tailscalePort, draft.tailscaleNetwork, draft.invite)
        }
        NoticeCard(state.routeNotice)
        Action("按所选诊断线路连接设备", enabled = state.canStart && state.routeTarget == draft.targetDeviceId.trim() &&
            state.routes.effective(draft.targetDeviceId.trim())?.grant in listOf("diagnostic_echo", "transport_socket"), primary = true) { store.connectTarget(draft.targetDeviceId) }
        if (draft.invite.isBlank()) Hint("也可粘贴伙伴提供的完整邀请，使用无需账号的诊断直连。")
        if (state.repairAuthorized) Hint("已确认重新配对：下一次握手将验证新身份，成功后请核对公钥并明确记住。")
        var reveal by remember { mutableStateOf(false) }
        Input("连接凭据 · ornova:// 邀请", draft.invite, { draft.invite = it; store.invalidateRoutes() },
            enabled = !state.busy, multiline = reveal, password = !reveal)
        Action(if (reveal) "隐藏连接凭据" else "查看连接凭据") { reveal = !reveal }
        Action("使用手动邀请诊断直连", enabled = state.canStart && (state.routes.selectedId == null || state.routes.selectedId == "direct") && draft.invite.isNotBlank(), primary = true) {
            store.connect(draft.invite, draft.targetDeviceId)
            draft.invite = ""
            reveal = false
        }
        if (state.info?.capabilities?.get("direct_udp") == false) Hint("当前引擎未提供 UDP 直连能力。")
        if (state.phase == LinkPhase.Listening) Hint("本机正在等待连接；主动连接其他设备前，请先停止监听。")
    }
}

@Composable
internal fun SessionPanel(state: ConnectionState, store: ConnectionStore, draft: ConnectionDraft) {
    Section("连接状态 · ${state.phase.label}") {
        state.activity?.let { Hint(it) }
        state.peerDeviceId?.let { SelectableValue("已认证对端", it) }
        state.controlSessionId?.let { SelectableValue("控制面会话", it) }
        state.tailnetSession?.let { session ->
            Hint("真实 Tailnet · ${session.identity?.peerName ?: state.activeRouteName ?: session.peerId} · ${session.label}")
            SelectableValue("Tailnet stable peer ID", session.peerId)
        }
        if (state.phase == LinkPhase.TransportReady) Hint("Tailscale 传输通路已就绪；尚无媒体画面、声音与输入会话。")
        state.sessionId?.let { SelectableValue("会话标识", it) }
        if (state.phase == LinkPhase.Connected) {
            state.authenticatedPeer?.let { peer ->
                SelectableValue("已认证 Ed25519 公钥", peer.publicKey)
                Hint(if (peer.remembered) "已记住此设备身份，后续连接将核验此公钥。" else "本次身份已通过加密握手认证。请与伙伴核对公钥，再选择是否记住。")
                if (!peer.remembered) Action(if (peer.replacesPublicKey != null) "记住新身份并替换原配对" else "记住此设备身份",
                    enabled = !state.busy) { store.rememberPeer() }
            }
            Hint("传输路径：${state.activeRouteName ?: "等待引擎报告"}")
            Input("探测消息（最多 495 字节）", draft.message, { draft.message = it }, enabled = !state.busy)
            Action("发送加密往返探测", enabled = !state.busy && draft.message.isNotBlank(), primary = true) { store.probe(draft.message) }
            LatencyValue(state.latency, Clock.System.now().toEpochMilliseconds())
            state.probeReply?.let { SelectableValue("已校验回包内容", it) }
        }
        state.pairingConflict?.let { conflict ->
            Hint("${conflict.device.name} 的身份与已记住的公钥不一致。请先向伙伴核实身份变更。")
            SelectableValue("原配对公钥", conflict.publicKey)
            if (!state.repairAuthorized) Action("重新配对此设备", enabled = !state.busy) { store.requestRepair() }
        }
        if (state.phase == LinkPhase.MediaAuthorized) {
            Hint("远控授权已建立；播放状态请查看远控卡片。")
            state.authenticatedPeer?.let { peer ->
                SelectableValue("已认证 Ed25519 公钥", peer.publicKey)
                if (!peer.remembered) Action("核对并记住设备身份", enabled = !state.busy) { store.rememberPeer() }
            }
        }
        if (state.phase == LinkPhase.Idle) Hint("选择伙伴设备并请求远程控制，或开启本机协助窗口等待伙伴。")
        if (state.canStop) Action(if (state.busy) "取消并关闭连接" else "断开 / 停止监听") { store.disconnect() }
        if (state.phase == LinkPhase.Stopping) Hint("正在等待原生请求结束并释放资源，请稍候。")
        Action("重新读取引擎状态", enabled = !state.busy) { store.reload() }
    }
    OverlayDialog(show = state.repairConfirmation, title = "确认重新配对", onDismissRequest = { store.cancelRepair() }) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Hint("确认已向伙伴核实身份变更后，将关闭当前连接并允许下一次握手使用新身份。旧公钥会保留到新身份认证成功且你选择记住。")
            Action("已核实，确认重新配对", primary = true) { store.confirmRepair() }
            Action("保留原配对") { store.cancelRepair() }
        }
    }
}

@Composable
internal fun HostScreen(state: ConnectionState, store: ConnectionStore, draft: ConnectionDraft) {
    Section("本机身份") {
        state.info?.let { info ->
            SelectableValue("设备 ID", info.deviceId)
            SelectableValue("Ed25519 身份公钥", info.publicKey)
            Hint("长期私钥由平台安全存储保管；这里只展示公开身份。")
        } ?: Hint("尚未读取到本机身份，请检查引擎状态。")
    }
    var advanced by remember { mutableStateOf(false) }
    Action(if (advanced) "收起诊断监听" else "高级 · 创建诊断邀请") { advanced = !advanced }
    if (!advanced) return
    Section("高级 · 创建诊断邀请") {
        Hint("填写对端可达的本机 IPv4 地址，例如 192.168.1.20。监听使用随机 UDP 端口，邀请按引擎返回的期限有效。")
        Input("本机通告 IP（留空由引擎选择）", draft.advertiseAddress, { draft.advertiseAddress = it }, enabled = !state.busy)
        Action("开启监听并创建邀请", enabled = state.canStart, primary = true) { store.listen(draft.advertiseAddress) }
        var showInvite by remember(state.invite) { mutableStateOf(false) }
        state.invite?.let { invite ->
            Action(if (showInvite) "隐藏设备连接凭据" else "查看 / 复制设备连接凭据") { showInvite = !showInvite }
            if (showInvite) SelectableValue("设备连接凭据 · 长按或选中文本复制", invite) else Hint("连接凭据：••••••••")
            state.address?.let { SelectableValue("邀请地址", it) }
            state.expiresAt?.let { value ->
                val deadline = value.toLongOrNull()?.let {
                    runCatching { Instant.fromEpochSeconds(it).toString().replace('T', ' ').removeSuffix("Z") + " UTC" }.getOrNull()
                } ?: value
                Hint("邀请到期：$deadline")
            }
            Hint("仅向希望建立连接的设备发送邀请。对端完成身份验证后，本页状态会更新。")
        }
    }
}
