// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

@Composable
internal fun ApprovalsContent(model: DesktopModel, m: ApprovalsModal) {
    val state = model.snapshot
    val now = state.nowMillis / 1000
    val incoming = state.account.controls.values.flatMap { profile ->
        profile.sessions.filter { it.target.deviceId == profile.deviceId && it.activeAt(now) }
    }
    val tailnet = state.tailnetApproval.sessions.filter { it.role == MediaRole.Host && !it.terminal }
    val approval = state.approval
    val tsApproval = state.tailnetApproval
    DialogTitle("远程协助请求")
    DialogDesc("核对请求方身份后明确批准")
    if (incoming.isEmpty() && tailnet.isEmpty()) DialogDesc("暂无请求")
    incoming.forEach { session ->
        DialogRow("请求方", session.initiator.deviceId)
        DialogRow("服务器", state.account.profiles.firstOrNull { it.id == session.profileId }?.name ?: session.profileId)
        DialogRow("状态", session.stateLabel)
        if (approval.confirmation == session) {
            DialogRow("公钥", session.initiator.publicKey)
            BtnRow {
                DSecondaryButton("返回", Modifier.weight(1f)) { model.submit(m, UiAction.CancelApproval) }
                DPrimaryButton("确认批准", Modifier.weight(1f), enabled = !m.busy && !approval.busy) { model.submit(m, UiAction.ConfirmApproval) }
            }
        } else BtnRow {
            if (session.state == "pending") {
                DSecondaryButton("拒绝", Modifier.weight(1f), enabled = !m.busy && !approval.busy) { model.submit(m, UiAction.Reject(session)) }
                DPrimaryButton("核对并批准", Modifier.weight(1f), enabled = !m.busy && !approval.busy) { model.submit(m, UiAction.RequestApproval(session)) }
            } else DSecondaryButton("结束会话", Modifier.weight(1f), enabled = !m.busy && !approval.busy) {
                if (state.media.authorization?.sessionId == session.id) model.submit(m, UiAction.Stop)
                else model.submit(m, UiAction.CloseApproval(session))
            }
        }
    }
    tailnet.forEach { session ->
        DialogRow("Tailscale", session.peerName)
        DialogRow("状态", session.label)
        if (tsApproval.confirmation == session) {
            DialogRow("伙伴地址", session.identity?.peerIp.orEmpty())
            BtnRow {
                DSecondaryButton("返回", Modifier.weight(1f)) { model.submit(m, UiAction.CancelTailnetApproval) }
                DPrimaryButton("确认批准", Modifier.weight(1f), enabled = !m.busy && !tsApproval.busy) { model.submit(m, UiAction.ConfirmTailnetApproval) }
            }
        } else BtnRow {
            if (session.canDecide(now)) {
                DSecondaryButton("拒绝", Modifier.weight(1f), enabled = !m.busy && !tsApproval.busy) { model.submit(m, UiAction.RejectTailnet(session)) }
                DPrimaryButton("核对并批准", Modifier.weight(1f), enabled = !m.busy && !tsApproval.busy) { model.submit(m, UiAction.RequestTailnetApproval(session)) }
            } else DSecondaryButton("结束会话", Modifier.weight(1f), enabled = !m.busy && !tsApproval.busy) { model.submit(m, UiAction.CloseTailnet(session)) }
        }
    }
    if (state.media.authorization?.role == MediaRole.Host) {
        DialogRow("媒体", state.media.phase.label)
        BtnRow { DSecondaryButton("停止远程协助", Modifier.weight(1f)) { model.submit(m, UiAction.Stop) } }
    }
    if (approval.busy || tsApproval.busy || state.connection.busy) DialogDesc("正在处理请求…", 0.dp)
    listOfNotNull(approval.notice?.message, tsApproval.notice?.message, state.connection.notice?.message, state.media.notice?.message)
        .distinct().forEach { ErrText(it) }
    BtnRow { DSecondaryButton("关闭", Modifier.weight(1f)) { model.closeModal() } }
}

@Composable
internal fun HostListening(model: DesktopModel) {
    val state = model.snapshot
    state.account.controls.values.filter { profile -> state.orderedIdentities().any { it.id == profile.profileId } }.forEach { profile ->
        val on = profile.listeningAt(state.nowMillis / 1000)
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val name = state.account.profiles.firstOrNull { it.id == profile.profileId }?.name ?: profile.profileId
            DTxt(name, modifier = Modifier.weight(1f), size = 13.sp)
            DSwitch(on, onChange = { if (!state.account.busy) model.perform(UiAction.Listen(profile.profileId, it)) },
                modifier = Modifier.semantics { contentDescription = "允许通过 $name 远程协助" })
        }
        DTxt(profile.deviceId, color = OreachTheme.colors.onSurface2, size = 13.sp)
        profile.notice?.let { DTxt(it.message, color = OreachTheme.colors.poor, size = 13.sp) }
    }
    if (state.tailscale.loggedIn) Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DTxt("允许 Tailscale 远程协助", modifier = Modifier.weight(1f), size = 13.sp)
        DSwitch(state.tailnetApproval.listening, onChange = {
            if (!state.tailnetApproval.busy) model.perform(UiAction.ListenTailnet(it && !state.tailnetApproval.stopping))
        }, modifier = Modifier.semantics { contentDescription = "允许 Tailscale 远程协助" })
    }
    if (state.account.busy || state.tailnetApproval.busy) DTxt("正在更新监听…", color = OreachTheme.colors.onSurface2, size = 13.sp)
    state.account.notice?.let { DTxt(it.message, color = OreachTheme.colors.poor, size = 13.sp) }
    state.tailnetApproval.notice?.let { DTxt(it.message, color = OreachTheme.colors.poor, size = 13.sp) }
}
