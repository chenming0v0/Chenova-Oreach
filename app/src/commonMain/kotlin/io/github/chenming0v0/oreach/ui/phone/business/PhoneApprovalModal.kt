// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*

@Composable
internal fun ApprovalModal(state: PhoneUiState, modal: PhoneModal.Approvals) {
    val s = state.snapshot
    val now = s.nowMillis / 1000
    val controls = s.account.controls.values.filter { profile -> profile.usableAt(now) && s.orderedIdentities().any { it.id == profile.profileId } }
    val sessions = controls.flatMap { profile -> profile.sessions.filter { it.activeAt(now) }.map { profile to it } }
    val tails = s.tailnetApproval.sessions.filter { !it.terminal }
    val busy = modal.pending || s.approval.busy || s.tailnetApproval.busy || s.connection.busy
    BusinessDialog(wide = true, onDismiss = state::pop) {
        DialogTitle("协助请求")
        DialogDesc("核对来源与设备后明确批准，授权才会进入媒体会话。")
        DialogBody {
            s.approval.confirmation?.let { request ->
                DialogSection("确认允许远程控制")
                DialogRow("来源", s.account.profiles.firstOrNull { it.id == request.profileId }?.name ?: request.profileId)
                DialogRow("请求设备", request.initiator.deviceId)
                DialogRow("本机设备", request.target.deviceId)
                DialogRow("权限", request.grant)
                DialogButtons {
                    PhoneButton("取消批准", Modifier.weight(1f), primary = false) { state.submit(modal, UiAction.CancelApproval) }
                    PhoneButton("确认批准", Modifier.weight(1f), enabled = !busy) { state.submit(modal, UiAction.ConfirmApproval) }
                }
            }
            s.tailnetApproval.confirmation?.let { request ->
                DialogSection("确认允许 Tailnet 伙伴远控")
                DialogRow("伙伴", request.peerName)
                DialogRow("设备 ID", request.peerId)
                DialogRow("线路", request.routeId)
                DialogButtons {
                    PhoneButton("取消批准", Modifier.weight(1f), primary = false) { state.submit(modal, UiAction.CancelTailnetApproval) }
                    PhoneButton("确认批准", Modifier.weight(1f), enabled = !busy) { state.submit(modal, UiAction.ConfirmTailnetApproval) }
                }
            }
            sessions.forEach { (profile, request) ->
                DialogSection(s.account.profiles.firstOrNull { it.id == profile.profileId }?.name ?: profile.profileId)
                DialogRow("伙伴设备", if (request.target.deviceId == profile.deviceId) request.initiator.deviceId else request.target.deviceId)
                DialogRow("状态", request.stateLabel)
                DialogButtons {
                    if (request.state == "pending" && request.target.deviceId == profile.deviceId) {
                        PhoneButton("拒绝", Modifier.weight(1f), primary = false, enabled = !busy) { state.submit(modal, UiAction.Reject(request)) }
                        PhoneButton("核对并批准", Modifier.weight(1f), enabled = !busy && profile.listeningAt(now)) { state.submit(modal, UiAction.RequestApproval(request)) }
                    } else {
                        PhoneButton("关闭会话", Modifier.weight(1f), primary = false, enabled = !busy) {
                            if (s.media.authorization?.sessionId == request.id) state.submit(modal, UiAction.Stop)
                            else state.submit(modal, UiAction.CloseApproval(request))
                        }
                    }
                }
                ErrorText(profile.notice?.message)
            }
            tails.forEach { request ->
                DialogSection("Tailscale · ${request.peerName}")
                DialogRow("状态", request.label)
                DialogButtons {
                    if (request.canDecide(now)) {
                        PhoneButton("拒绝", Modifier.weight(1f), primary = false, enabled = !busy) { state.submit(modal, UiAction.RejectTailnet(request)) }
                        PhoneButton("核对并批准", Modifier.weight(1f), enabled = !busy && s.tailnetApproval.listening) { state.submit(modal, UiAction.RequestTailnetApproval(request)) }
                    } else {
                        PhoneButton("关闭会话", Modifier.weight(1f), primary = false, enabled = !busy) { state.submit(modal, UiAction.CloseTailnet(request)) }
                    }
                }
            }
            if (sessions.isEmpty() && tails.isEmpty()) Footnote("暂无待处理会话；开启监听后等待伙伴请求", center = true)
            ModalStatus(state, modal)
            if (!modal.pending && busy) WaitingBox("正在处理会话，请等待实际结果…")
            ErrorText(s.approval.notice?.message ?: s.tailnetApproval.notice?.message ?: s.connection.notice?.message ?: s.media.notice?.message)
            if (s.media.authorization?.role == MediaRole.Host) DialogRow("本机会话", s.media.phase.label)
        }
        DialogButtons { PhoneButton("关闭", Modifier.weight(1f), primary = false, onClick = state::pop) }
    }
}
