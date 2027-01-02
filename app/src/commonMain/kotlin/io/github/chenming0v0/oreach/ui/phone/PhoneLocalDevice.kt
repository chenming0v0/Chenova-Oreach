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
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PText("本机 · ${device.via.joinToString(" · ") { if (it == "ts") "TS" else if (it == "official") "官方" else "自有服务器" }}", PhoneType.label)
            PText("在同账号的另一台设备上选择本机即可连接。", PhoneType.caption, c.onSurface2)
            PText(snapshot.localTailnetStatus(), PhoneType.caption, c.onSurface2, Modifier.padding(top = 8.dp))
            snapshot.tailscale.selfName?.let { PText("TS 节点：${tailscaleDisplayName(it)}", PhoneType.caption, c.onSurface2) }
            if (snapshot.tailscale.addresses.isNotEmpty()) PText(snapshot.tailscale.addresses.joinToString(" · "), PhoneType.caption, c.onSurface2)
            snapshot.account.controls.values.filter { control -> snapshot.orderedIdentities().any { it.id == control.profileId } }.forEach { control ->
                val name = snapshot.account.profiles.firstOrNull { it.id == control.profileId }?.name ?: "服务器"
                val status = if (control.listeningAt(snapshot.nowMillis / 1000)) "可远控" else "正在准备连接"
                PText("$name · $status", PhoneType.caption, c.onSurface2)
                ErrorText(control.notice?.message)
            }
            ErrorText(snapshot.tailnetHost.notice?.message ?: snapshot.account.notice?.message ?: state.actionError)
        }
    }
}
