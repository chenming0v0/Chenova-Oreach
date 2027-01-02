// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

@Composable
internal fun LocalDeviceConnections(model: DesktopModel) {
    val state = model.snapshot
    val c = OreachTheme.colors
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.surface).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        DTxt("本机连接状态", size = 17.sp)
        DTxt("在同账号的另一台设备上选择本机即可连接。", color = c.onSurface2, size = 13.sp)
        DTxt(state.localTailnetStatus(), color = if (state.tailscale.loggedIn) c.good else c.onSurface2, size = 14.sp)
        state.tailscale.selfName?.let { DTxt("TS 节点：${tailscaleDisplayName(it)}", color = c.onSurface2, size = 13.sp) }
        state.tailscale.selfId?.let { DTxt("TS 节点 ID：$it", color = c.onSurface2, size = 13.sp) }
        if (state.tailscale.addresses.isNotEmpty()) DTxt("TS 地址：${state.tailscale.addresses.joinToString(" · ")}", color = c.onSurface2, size = 13.sp)
        state.account.controls.values.forEach { profile ->
            val name = state.account.profiles.firstOrNull { it.id == profile.profileId }?.name ?: profile.profileId
            DTxt("$name · ${if (profile.listeningAt(state.nowMillis / 1000)) "可远控" else "正在准备连接"}",
                color = c.onSurface2, size = 13.sp)
            profile.notice?.let { DTxt(it.message, color = c.poor, size = 13.sp) }
        }
    }
}
