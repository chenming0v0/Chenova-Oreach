// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui

import androidx.compose.runtime.Composable
import io.github.chenming0v0.oreach.domain.AccountState
import io.github.chenming0v0.oreach.domain.AccountStore
import io.github.chenming0v0.oreach.domain.ApprovalState
import io.github.chenming0v0.oreach.domain.ControlSessionStore
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun ControlSessionsPanel(account: AccountState, accounts: AccountStore, approval: ApprovalState,
    sessions: ControlSessionStore, canAccept: Boolean, now: Long, canAcceptMedia: Boolean = false) {
    Section("账号协助 · 监听与审批") {
        if (account.controls.isEmpty()) Hint("登录并注册当前设备后，可开启两分钟协助窗口，在这里审批伙伴的请求。")
        account.controls.values.forEach { profile ->
            Text(account.profiles.firstOrNull { it.id == profile.profileId }?.name ?: profile.origin)
            SelectableValue("本机注册设备", profile.deviceId)
            Hint(if (profile.listeningAt(now / 1000)) "正在接受协助请求 · 授权窗口剩余 ${(profile.listeningUntil - now / 1000).coerceAtLeast(0)} 秒"
                else "已注册 · 当前未开启审批窗口")
            Hint(if (profile.leaseExpiresAt > now / 1000) "在线租约有效，剩余 ${profile.leaseExpiresAt - now / 1000} 秒" else "尚无有效在线租约")
            Action(if (profile.listeningAt(now / 1000)) "停止接受请求" else "开启两分钟协助窗口", enabled = !account.busy) {
                accounts.listen(profile.profileId, !profile.listeningAt(now / 1000))
            }
            profile.notice?.let { Hint("${it.message}（${it.code}）") }
            if (profile.sessions.isEmpty()) Hint("暂无会话请求")
            profile.sessions.sortedByDescending { it.expiresAt }.forEach { session ->
                Text("${session.stateLabel} · ${if (session.target.deviceId == profile.deviceId) "收到的请求" else "发出的请求"}")
                SelectableValue("会话 ID", session.id)
                SelectableValue("伙伴设备", if (session.target.deviceId == profile.deviceId) session.initiator.deviceId else session.target.deviceId)
                Hint("请求权限：${if (session.grant == "diagnostic_echo") "验证身份与加密通路" else if (session.grant == "media_session") "查看画面、声音与远程输入" else session.grant} · 版本 ${session.revision}")
                if (session.grant == "media_session" && !canAcceptMedia) Hint("本平台尚未接入屏幕共享，请完成平台装配后再批准。")
                session.closeReason?.let { Hint("关闭原因：${when (it) {
                    "device_revoked" -> "设备已撤销"; "account_suspended" -> "账号已停用"; "user_cancelled" -> "用户取消"
                    "connect_failed" -> "连接失败"; "coordination_complete" -> "协调结束"; else -> it
                }}") }
                if (session.state == "accepted") Hint("批准已生效，实际传输状态请查看连接状态卡。")
                if (session.activeAt(now / 1000)) {
                    if (session.state == "pending" && session.target.deviceId == profile.deviceId) {
                        SelectableValue("发起者公钥", session.initiator.publicKey)
                        Action("接受", enabled = canAccept && !approval.busy && profile.listeningAt(now / 1000) && (session.grant == "diagnostic_echo" || (session.grant == "media_session" && canAcceptMedia)),
                            primary = true) { sessions.approve(session) }
                        Action("拒绝此请求", enabled = !approval.busy) { sessions.reject(session) }
                    }
                    Action("关闭此会话", enabled = !approval.busy) { sessions.close(session) }
                } else if (session.expiresAt <= now / 1000) Hint("授权已过期，不能继续批准或使用。")
            }
        }
        account.message?.let { Hint(it) }
        Action("刷新注册与会话状态", enabled = !account.busy) { accounts.refreshControls() }
    }
    NoticeCard(approval.notice)
}
