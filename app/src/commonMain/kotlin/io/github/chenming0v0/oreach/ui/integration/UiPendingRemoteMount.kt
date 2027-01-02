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
import io.github.chenming0v0.oreach.ui.desktop.RemoteWindow
import io.github.chenming0v0.oreach.ui.keymap.KeymapState
import io.github.chenming0v0.oreach.ui.phone.Spinner
import io.github.chenming0v0.oreach.ui.session.*

/** 授权到达前也使用正式串流外壳，媒体和输入仍等待真实会话。 */
@Composable
internal fun PendingRemoteMount(mount: UiSessionMount, phone: Boolean) {
    val snapshot = mount.snapshot
    val pending = snapshot.remotePendingConnection ?: return
    val info = snapshot.pendingRemoteInfo()
    val status = snapshot.pendingConnectionStatus()
    val failed = pending.failure != null
    // 这里只取桌面窗口能力，不挂载未授权的媒体或输入。
    val window = if (phone) null else LocalUiRemotePlatform.current?.presentation?.invoke(snapshot.media)
    val actions = RemoteSessionActions(stop = mount.onStop, minimize = window?.minimize,
        restore = window?.restore, maximize = window?.maximize)
    val runtime = RemoteRuntimeState(error = status.takeIf { !phone && failed })
    val remote = remember(pending.device.trustKey, pending.startedAt) { RemoteSessionState(info, actions, runtime) }
    SideEffect { remote.update(info, runtime, RemoteStatistics(), actions) }
    if (phone) {
        PhoneRemoteScreen(remote, remember(remote) { KeymapState(sessionOnly = true) },
            mediaContent = { modifier, _ -> RemoteConnectionProgress(info.name, status, modifier, failed, mount.onStop) },
            guideSeen = true, guideReady = false)
    } else {
        RemoteWindow(remote, mediaContent = { _, _ -> }, windowMaximized = window?.windowMaximized == true,
            connectionStatus = status, onRetry = mount.onRetry.takeIf { failed })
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
