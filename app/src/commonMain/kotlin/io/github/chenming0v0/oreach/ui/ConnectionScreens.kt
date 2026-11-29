// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.ConnectionState
import io.github.chenming0v0.oreach.domain.ConnectionStore
import io.github.chenming0v0.oreach.domain.LinkPhase
import kotlin.math.roundToLong
import kotlin.time.Instant

internal class ConnectionDraft {
    var invite by mutableStateOf("")
    var advertiseAddress by mutableStateOf("")
    var message by mutableStateOf("hello")
}

@Composable
internal fun ConnectScreen(state: ConnectionState, store: ConnectionStore, draft: ConnectionDraft, wide: Boolean) {
    PreviewNotice()
    if (wide) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        Column(Modifier.weight(1f)) { InviteInput(state, store, draft) }
        Column(Modifier.weight(1f)) { SessionPanel(state, store, draft) }
    } else {
        InviteInput(state, store, draft)
        SessionPanel(state, store, draft)
    }
    NoticeCard(state.notice)
}

@Composable
private fun InviteInput(state: ConnectionState, store: ConnectionStore, draft: ConnectionDraft) {
    Section("连接另一台设备") {
        Hint("让对端在「本机」页创建邀请，再将 ornova:// 邀请粘贴到这里。邀请包含短期准入凭据，请通过可信渠道交换。")
        Input("粘贴邀请 URI 或邀请文件中的完整文本", draft.invite, { draft.invite = it }, enabled = !state.busy, multiline = true)
        Action("验证邀请并连接", enabled = state.canStart && draft.invite.isNotBlank(), primary = true) {
            store.connect(draft.invite)
            draft.invite = ""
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
            Hint("传输路径：Ornova UDP 直连")
            Input("探测消息（最多 495 字节）", draft.message, { draft.message = it }, enabled = !state.busy)
            Action("发送加密往返探测", enabled = !state.busy && draft.message.isNotBlank(), primary = true) { store.probe(draft.message) }
            state.rttMs?.let { TextResult("往返时延：${(it * 100).roundToLong() / 100.0} ms") }
            state.probeReply?.let { SelectableValue("已校验回包内容", it) }
        }
        if (state.phase == LinkPhase.Idle) Hint("尚未建立通路。导入邀请，或在「本机」页等待对端连接。")
        if (state.canStop) Action(if (state.busy) "取消并关闭连接" else "断开 / 停止监听") { store.disconnect() }
        if (state.phase == LinkPhase.Stopping) Hint("正在等待原生请求结束并释放资源，请稍候。")
        Action("重新读取引擎状态", enabled = !state.busy) { store.reload() }
    }
}

@Composable
private fun TextResult(text: String) = top.yukonga.miuix.kmp.basic.Text(text)

@Composable
internal fun HostScreen(state: ConnectionState, store: ConnectionStore, draft: ConnectionDraft) {
    PreviewNotice()
    Section("本机身份") {
        state.info?.let { info ->
            SelectableValue("设备 ID", info.deviceId)
            SelectableValue("Ed25519 身份公钥", info.publicKey)
            Hint("长期私钥由平台安全存储保管；这里只展示公开身份。")
        } ?: Hint("尚未读取到本机身份，请检查引擎状态。")
    }
    Section("邀请另一台设备") {
        Hint("填写对端可达的本机 IPv4 地址，例如 192.168.1.20。监听使用随机 UDP 端口，邀请按引擎返回的期限有效。")
        Input("本机通告 IP（留空由引擎选择）", draft.advertiseAddress, { draft.advertiseAddress = it }, enabled = !state.busy)
        Action("开启监听并创建邀请", enabled = state.canStart, primary = true) { store.listen(draft.advertiseAddress) }
        state.invite?.let { invite ->
            SelectableValue("长按或选中文本复制邀请", invite)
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
    SessionPanel(state, store, draft)
    NoticeCard(state.notice)
}
