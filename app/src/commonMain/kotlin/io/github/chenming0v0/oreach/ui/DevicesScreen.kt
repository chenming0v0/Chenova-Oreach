// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.AccountState
import io.github.chenming0v0.oreach.domain.AccountStore
import io.github.chenming0v0.oreach.domain.ConnectionState
import io.github.chenming0v0.oreach.domain.DeviceLibrary
import io.github.chenming0v0.oreach.domain.DeviceLibraryState
import io.github.chenming0v0.oreach.domain.RemoteDevice
import io.github.chenming0v0.oreach.domain.TailscaleState
import io.github.chenming0v0.oreach.domain.TAILSCALE_IDENTITY
import io.github.chenming0v0.oreach.domain.SavedDevice
import io.github.chenming0v0.oreach.ui.integration.tailscaleDisplayName
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.utils.PressFeedbackType

@Composable
internal fun DevicesScreen(account: AccountState, accounts: AccountStore, connection: ConnectionState,
    library: DeviceLibrary, saved: DeviceLibraryState, now: Long, onServers: () -> Unit, onAssist: (String) -> Unit, tailscale: TailscaleState = TailscaleState()) {
    var revoke by remember { mutableStateOf<RemoteDevice?>(null) }
    var details by remember { mutableStateOf<RemoteDevice?>(null) }
    FeatureCard(onClick = { onAssist("") }) {
        Text("这台设备")
        connection.info?.let { SelectableValue("设备 ID", it.deviceId) } ?: Hint("正在读取本机身份")
        Hint("${connection.phase.label} · 邀请伙伴协助  ›")
    }
    if (account.displayIdentity == null) Section("登录后查看我的设备") {
        Hint("未登录。登录官方或自建服务器后，这里会显示账号下的真实设备。")
        Action("前往服务器登录", primary = true, onClick = onServers)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f)) { Action("刷新设备", enabled = !account.busy && account.storedProfileIds.isNotEmpty()) { accounts.refreshAccounts() } }
        Column(Modifier.weight(1f)) { Action("添加 / 管理账号", onClick = onServers) }
    }
    listOf(true, false).forEach { online ->
        val devices = account.devices.filter {
            it.onlineAt(now / 1000) == online && !account.isLocalTarget(SavedDevice(it.id, it.name, it.profileId), connection.info, tailscale)
        }
        val peers = tailscale.peers.filter {
            it.online == online && !account.isLocalTarget(SavedDevice(it.id, it.name, TAILSCALE_IDENTITY), connection.info, tailscale)
        }
        Text("${if (online) "在线设备" else "离线设备"}  ${devices.size + peers.size}")
        if (devices.isEmpty() && peers.isEmpty()) Hint(if (online) "暂无在线设备" else "暂无离线设备")
        devices.forEach { device ->
            Card(modifier = Modifier.fillMaxWidth().heightIn(min = 88.dp), cornerRadius = ComponentTokens.cardRadius,
                insideMargin = PaddingValues(20.dp), pressFeedbackType = PressFeedbackType.Sink, onClick = { onAssist(device.id) }) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    DeviceGlyph(device.platform)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(device.name)
                        Hint("${device.platform} · ${account.profiles.firstOrNull { it.id == device.profileId }?.name.orEmpty()}")
                        Hint(if (online) if (device.acceptingSessions) "在线 · 可直接连接" else "在线 · 远控尚未就绪" else "离线")
                    }
                    Text("›")
                }
                Action("设备详情 / 收藏 / 撤销") { details = device }
            }
        }
        peers.forEach { peer ->
            FeatureCard(onClick = { onAssist(peer.id) }) {
                Text(tailscaleDisplayName(peer.name))
                Hint("Tailscale · ${if (online) "在线" else "离线"} · ${peer.path}")
                SelectableValue("Tailnet stable peer ID", peer.id)
                Action("申请此设备远程控制", enabled = online) { onAssist(peer.id) }
            }
        }
    }
    account.servers.forEach { (id, snapshot) ->
        snapshot.notice?.let { Section(account.profiles.firstOrNull { it.id == id }?.name ?: "服务器") { Hint(it.message) } }
        if (snapshot.nextCursor != null) Action("加载更多 · ${account.profiles.firstOrNull { it.id == id }?.name}", enabled = !account.busy) { accounts.loadMoreDevices(id) }
    }
    val current = details?.let { selected -> account.devices.firstOrNull { it.key == selected.key } }
    OverlayDialog(show = current != null, title = current?.name, onDismissRequest = { details = null }) {
        current?.let { device ->
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                SelectableValue("设备 ID", device.id)
                Hint("系统：${device.platform}")
                Hint(if (device.onlineAt(now / 1000)) "服务器报告在线；连接时仍需验证实际路径。" else "设备离线，请先让设备上线。")
                val entry = SavedDevice(device.id, device.name, device.profileId)
                val favorite = saved.devices.any { it.key == entry.key && it.favorite }
                Action(if (favorite) "取消收藏" else "收藏设备") { library.toggleFavorite(entry) }
                Action("在远程协助中打开", primary = true) { onAssist(device.id); details = null }
                Action("撤销此设备注册", enabled = !account.busy) { revoke = device; details = null }
                Action("关闭") { details = null }
            }
        }
    }
    OverlayDialog(show = revoke != null, title = "撤销设备注册", onDismissRequest = { revoke = null }) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            revoke?.let { device ->
                Hint("撤销 ${device.name} 在 ${account.profiles.firstOrNull { it.id == device.profileId }?.name} 的注册与授权会话。再次使用需要重新注册。")
                Action("确认撤销", enabled = !account.busy, primary = true) { accounts.revokeDevice(device.profileId, device.id); revoke = null }
                Action("取消") { revoke = null }
            }
        }
    }
    NoticeCard(saved.notice)
    NoticeCard(account.notice)
}

@Composable
private fun DeviceGlyph(platform: String) {
    val color = LocalTokens.current.accent
    Canvas(Modifier.size(42.dp)) {
        val mobile = platform.equals("android", ignoreCase = true)
        val x = if (mobile) size.width * .25f else size.width * .08f
        val width = if (mobile) size.width * .5f else size.width * .84f
        drawRoundRect(color, Offset(x, size.height * .12f), Size(width, size.height * .65f), CornerRadius(4f, 4f), style = Stroke(2.dp.toPx()))
        if (mobile) drawCircle(color, 2.dp.toPx(), Offset(size.width / 2, size.height * .66f))
        else {
            drawLine(color, Offset(size.width / 2, size.height * .77f), Offset(size.width / 2, size.height * .9f), 2.dp.toPx())
            drawLine(color, Offset(size.width * .3f, size.height * .9f), Offset(size.width * .7f, size.height * .9f), 2.dp.toPx())
        }
    }
}
