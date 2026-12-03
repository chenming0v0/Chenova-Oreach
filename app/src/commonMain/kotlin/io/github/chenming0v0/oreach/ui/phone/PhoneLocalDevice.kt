// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.*

@Composable
internal fun PhoneLocalDeviceConnections(state: PhoneUiState, device: PhoneDevice) {
    val snapshot = state.snapshot
    val c = OreachTheme.colors
    PhoneCard {
        PText("本机 · ${device.via.joinToString(" · ") { if (it == "ts") "TS" else if (it == "official") "官方" else "自有服务器" }}", PhoneType.label)
        PText("在另一台设备选择本机，在此批准远程协助请求。", PhoneType.caption, c.onSurface2)
        PText(snapshot.localTailnetStatus(), PhoneType.caption, c.onSurface2, Modifier.padding(top = 8.dp))
        snapshot.tailscale.selfName?.let { PText("TS 节点：$it", PhoneType.caption, c.onSurface2) }
        if (snapshot.tailscale.addresses.isNotEmpty()) PText(snapshot.tailscale.addresses.joinToString(" · "), PhoneType.caption, c.onSurface2)
        snapshot.account.controls.values.filter { control -> snapshot.orderedIdentities().any { it.id == control.profileId } }.forEach { control ->
            val enabled = control.listeningAt(snapshot.nowMillis / 1000)
            val name = snapshot.account.profiles.firstOrNull { it.id == control.profileId }?.name ?: "服务器"
            PhoneRow("允许通过 $name 远程协助") {
                PhoneSwitch(enabled, enabled = !snapshot.account.busy, label = "允许通过 $name 远程协助",
                    onToggle = { state.perform(UiAction.Listen(control.profileId, !enabled)) })
            }
            ErrorText(control.notice?.message)
        }
        if (snapshot.tailscale.loggedIn) PhoneRow("允许 Tailscale 远程协助") {
            PhoneSwitch(snapshot.tailnetApproval.listening, enabled = !snapshot.tailnetApproval.busy,
                label = "允许 Tailscale 远程协助",
                onToggle = { state.perform(UiAction.ListenTailnet(!snapshot.tailnetApproval.listening && !snapshot.tailnetApproval.stopping)) })
        }
        ErrorText(snapshot.tailnetApproval.notice?.message ?: snapshot.account.notice?.message ?: state.actionError)
        PhoneButton("查看协助请求", Modifier.fillMaxWidth(), primary = false) { state.push(PhoneModal.Approvals()) }
    }
}
