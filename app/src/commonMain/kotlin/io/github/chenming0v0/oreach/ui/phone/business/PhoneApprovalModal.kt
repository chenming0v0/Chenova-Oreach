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
    val tails = s.tailnetApproval.sessions.filter { it.role == MediaRole.Host && !it.terminal }
    val busy = modal.pending || s.approval.busy || s.tailnetApproval.busy || s.connection.busy
    BusinessDialog(wide = true, onDismiss = state::pop) {
        DialogTitle("协助请求")
        DialogDesc("核对请求方身份后接受连接")
        DialogBody {
            sessions.forEach { (profile, request) ->
                DialogSection(s.account.profiles.firstOrNull { it.id == profile.profileId }?.name ?: profile.profileId)
                DialogRow("伙伴设备", if (request.target.deviceId == profile.deviceId) request.initiator.deviceId else request.target.deviceId)
                DialogRow("状态", request.stateLabel)
                val incoming = request.state == "pending" && request.target.deviceId == profile.deviceId
                if (incoming) DialogRow("请求权限", if (request.grant == "media_session") "远程控制" else "连接诊断")
                DialogButtons {
                    if (incoming) {
                        PhoneButton("拒绝", Modifier.weight(1f), primary = false, enabled = !busy) { state.submit(modal, UiAction.Reject(request)) }
                        PhoneButton("接受", Modifier.weight(1f), enabled = !busy && profile.listeningAt(now) && s.connection.canStart &&
                            !s.media.retainsResources && (request.grant != "media_session" || s.media.platform.hostAvailable)) {
                            state.submit(modal, UiAction.Approve(request))
                        }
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
                if (request.canDecide(now)) DialogRow("伙伴地址", request.identity?.peerIp.orEmpty())
                DialogButtons {
                    if (request.canDecide(now)) {
                        PhoneButton("拒绝", Modifier.weight(1f), primary = false, enabled = !busy) { state.submit(modal, UiAction.RejectTailnet(request)) }
                        PhoneButton("接受远控", Modifier.weight(1f), enabled = !busy && s.tailnetApproval.listening && !s.tailnetApproval.stopping &&
                            s.connection.canStart && !s.media.retainsResources && s.media.platform.hostAvailable) {
                            state.submit(modal, UiAction.ApproveTailnet(request))
                        }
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
