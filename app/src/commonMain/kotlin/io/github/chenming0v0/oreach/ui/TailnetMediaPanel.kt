// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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

@Composable
internal fun TailnetMediaPanel(tunnel: TailscaleState, state: TailnetApprovalState, store: TailnetApprovalStore,
    canAccept: Boolean, hostAvailable: Boolean, now: Long) {
    var port by remember { mutableStateOf(TAILNET_MEDIA_PORT.toString()) }
    Section("Tailnet 协助 · 监听与批准") {
        if (!tunnel.loggedIn) Hint("在服务器页登录 Tailscale 后，可在这里开启本机媒体协助。")
        else {
            Hint("当前 Tailnet 身份：${tunnel.displayName}")
            Hint("伙伴只能在你开启监听后申请；每次共享画面、声音与可用输入权限都需要明确批准。")
            if (!hostAvailable) Hint("当前平台尚未提供屏幕共享流程。")
            Input("Tailnet 媒体批准端口", port, { port = it }, enabled = !state.listening && !state.busy && !state.stopping)
            if (state.listening) {
                Hint(if (state.stopping) "正在停止监听并回收会话" else "本机已明确开启 Tailnet 协助监听")
                state.address?.let { SelectableValue("伙伴连接地址", it) }
            }
            Action(if (state.stopping) "重试停止 Tailnet 监听与会话" else if (state.listening) "停止 Tailnet 监听与会话" else "开启 Tailnet 协助监听",
                enabled = !state.busy && (state.listening || state.stopping || canAccept), primary = !state.listening) {
                if (state.listening || state.stopping) store.stop() else store.listen(port)
            }
            Action("刷新 Tailnet 请求", enabled = !state.busy) { store.refresh() }
            state.sessions.sortedByDescending { it.expiresAt ?: 0 }.forEach { session ->
                Text("${session.peerName} · ${session.label}")
                SelectableValue("Tailnet stable peer ID", session.peerId)
                Hint("来源：真实 Tailnet · ${if (session.role == MediaRole.Host) "收到的申请" else "发出的申请"}")
                SelectableValue("媒体申请会话", session.sessionId)
                session.expiresAt?.let { Hint("当前批准期限剩余 ${(it - now / 1000).coerceAtLeast(0)} 秒") }
                if (session.canDecide(now / 1000)) {
                    Action("核对 Tailnet 伙伴并批准", enabled = canAccept && state.listening && !state.stopping && !state.busy,
                        primary = true) { store.requestApproval(session) }
                    Action("拒绝 Tailnet 请求", enabled = state.listening && !state.stopping && !state.busy) { store.reject(session) }
                }
                if (!session.terminal) Action("取消此 Tailnet 会话", enabled = !state.busy) { store.cancel(session) }
                session.error?.let { NoticeCard(noticeForCode(it)) }
            }
            if (state.sessions.isEmpty()) Hint("暂无 Tailnet 媒体请求")
        }
        NoticeCard(state.notice)
    }
    OverlayDialog(show = state.confirmation != null, title = "确认 Tailnet 屏幕共享", onDismissRequest = store::cancelApproval) {
        Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            state.confirmation?.let { session ->
                Text(session.peerName)
                SelectableValue("Tailnet stable peer ID", session.peerId)
                SelectableValue("本次媒体会话", session.sessionId)
                Hint("来源：真实 Tailnet · 请求版本 ${session.revision}")
                Hint("允许此伙伴查看本机画面、接收可用声音并通过已授权输入控制本机。系统屏幕共享权限还会单独确认，可随时停止。")
                Hint("申请剩余 ${((session.expiresAt ?: 0) - now / 1000).coerceAtLeast(0)} 秒")
                Action("确认伙伴身份并允许共享", primary = true, enabled = canAccept && !state.busy &&
                    state.listening && !state.stopping && session.canDecide(now / 1000)) { store.confirmApproval() }
                Action("返回核对") { store.cancelApproval() }
            }
        }
    }
}
