// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.desktop.RemoteWindow
import io.github.chenming0v0.oreach.ui.keymap.KeymapState
import io.github.chenming0v0.oreach.ui.phone.Spinner
import io.github.chenming0v0.oreach.ui.session.*

/** 授权到达前也使用正式串流外壳，媒体和输入仍等待真实会话。 */
@Composable
internal fun PendingRemoteMount(mount: UiSessionMount, phone: Boolean) {
    val snapshot = mount.snapshot
    val pending = requireNotNull(snapshot.pendingConnection)
    val source = when {
        pending.device.profileId == TAILSCALE_IDENTITY -> RemoteSource.TAILSCALE
        snapshot.account.profiles.any { it.id == pending.device.profileId && it.source == IdentitySource.Official } -> RemoteSource.OFFICIAL
        else -> RemoteSource.SERVER
    }
    val info = RemoteSessionInfo(pending.device.name, pending.device.id,
        RemotePath(source.label, "等待实际路径", source))
    val actions = RemoteSessionActions(stop = mount.onStop)
    val remote = remember(pending.device.trustKey, pending.startedAt) { RemoteSessionState(info, actions) }
    SideEffect { remote.update(info, RemoteRuntimeState(), RemoteStatistics(), actions) }
    val content: @Composable (Modifier, RemoteSurfaceOptions) -> Unit = { modifier, _ ->
        RemoteConnectionProgress(pending.device.name, snapshot.pendingConnectionStatus(),
            modifier, pending.failure != null, mount.onStop)
    }
    if (phone) PhoneRemoteScreen(remote, remember(remote) { KeymapState(sessionOnly = true) }, content,
        guideSeen = true, guideReady = false)
    else RemoteWindow(remote, content)
}

internal fun UiSnapshot.pendingConnectionStatus(): String {
    val pending = pendingConnection ?: return media.phase.label
    return pending.failure ?: when {
        connection.phase == LinkPhase.Stopping -> "正在结束上一次连接"
        connection.phase == LinkPhase.Unknown -> "正在准备连接"
        pending.submitted -> connection.activity ?: "正在建立设备连接"
        pending.device.profileId == TAILSCALE_IDENTITY && (!tailscale.ready || tailscale.busy) -> "正在准备 Tailscale 连接"
        connection.routesBusy -> "正在查询设备线路"
        else -> "正在连接设备"
    }
}

@Composable
internal fun RemoteConnectionProgress(name: String, status: String, modifier: Modifier = Modifier,
    failed: Boolean = false, onStop: () -> Unit) {
    Box(modifier.fillMaxSize().background(RemotePalette.page), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 420.dp).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (!failed) Spinner(RemotePalette.blue, 32.dp)
            BasicText(if (failed) "连接失败" else "正在连接 $name",
                style = TextStyle(color = RemotePalette.white, fontSize = 18.sp, textAlign = TextAlign.Center))
            BasicText(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = TextStyle(color = RemotePalette.white70, fontSize = 14.sp, textAlign = TextAlign.Center))
            BasicText(if (failed) "返回设备" else "取消连接",
                Modifier.clip(RoundedCornerShape(10.dp)).background(RemotePalette.white10)
                    .clickable(role = Role.Button, onClick = onStop).padding(horizontal = 24.dp, vertical = 12.dp),
                style = TextStyle(color = RemotePalette.white, fontSize = 14.sp))
        }
    }
}
