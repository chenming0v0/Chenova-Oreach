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
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.ConnectionState
import io.github.chenming0v0.oreach.domain.ConnectionStore
import io.github.chenming0v0.oreach.domain.LinkPhase
import kotlin.time.Clock
import kotlin.time.Instant

internal class ConnectionDraft {
    var targetDeviceId by mutableStateOf("")
    var invite by mutableStateOf("")
    var advertiseAddress by mutableStateOf("")
    var message by mutableStateOf("hello")
}

@Composable
internal fun ConnectScreen(state: ConnectionState, store: ConnectionStore, draft: ConnectionDraft, wide: Boolean) {
    if (wide) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        Column(Modifier.weight(1f)) { InviteInput(state, store, draft) }
        Column(Modifier.weight(1f)) { SessionPanel(state, store, draft) }
    } else {
        InviteInput(state, store, draft)
        SessionPanel(state, store, draft)
    }
    NoticeCard(state.notice)
    PreviewNotice()
}

@Composable
private fun InviteInput(state: ConnectionState, store: ConnectionStore, draft: ConnectionDraft) {
    Section("协助伙伴的设备") {
        Input("伙伴的设备 ID", draft.targetDeviceId, { draft.targetDeviceId = it; store.clearTargetLatency() }, enabled = !state.busy)
        Hint("设备 ID 可选填，用于核对对端身份。当前使用伙伴提供的完整邀请。邀请含短期连接凭据。")
        var reveal by remember { mutableStateOf(false) }
        Input("连接凭据 · ornova:// 邀请", draft.invite, { draft.invite = it; store.clearTargetLatency() },
            enabled = !state.busy, multiline = reveal, password = !reveal)
        Action(if (reveal) "隐藏连接凭据" else "查看连接凭据") { reveal = !reveal }
        Action("验证邀请并连接", enabled = state.canStart && state.routes.effective() != null && draft.invite.isNotBlank(), primary = true) {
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
        state.sessionId?.let { SelectableValue("会话标识", it) }
        if (state.phase == LinkPhase.Connected) {
            Hint("传输路径：${state.activeRouteName ?: "等待引擎报告"}")
            Input("探测消息（最多 495 字节）", draft.message, { draft.message = it }, enabled = !state.busy)
            Action("发送加密往返探测", enabled = !state.busy && draft.message.isNotBlank(), primary = true) { store.probe(draft.message) }
            LatencyValue(state.latency, Clock.System.now().toEpochMilliseconds())
            state.probeReply?.let { SelectableValue("已校验回包内容", it) }
        }
        if (state.phase == LinkPhase.Idle) Hint("尚未建立通路。导入邀请，或在本页的「邀请伙伴协助」等待对端连接。")
        if (state.canStop) Action(if (state.busy) "取消并关闭连接" else "断开 / 停止监听") { store.disconnect() }
        if (state.phase == LinkPhase.Stopping) Hint("正在等待原生请求结束并释放资源，请稍候。")
        Action("重新读取引擎状态", enabled = !state.busy) { store.reload() }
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
    Section("邀请伙伴协助") {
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
