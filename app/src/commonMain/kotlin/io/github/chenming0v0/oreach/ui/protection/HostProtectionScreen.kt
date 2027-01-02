// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.protection

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.domain.LinkPhase
import io.github.chenming0v0.oreach.domain.MediaPhase
import io.github.chenming0v0.oreach.ui.integration.UiSnapshot
import io.github.chenming0v0.oreach.ui.integration.tailscaleDisplayName
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

/** 保护应用内容，不改变屏幕共享和原生输入的所有权。 */
@Composable
fun HostProtectionScreen(snapshot: UiSnapshot, modifier: Modifier = Modifier, onDisconnect: () -> Unit) {
    val c = OreachTheme.colors
    val muted = if (c.isDark) Color(0xFFB2C4DE) else Color(0xFF536B89)
    val background = if (c.isDark) listOf(Color(0xFF101720), Color(0xFF142C4B), Color(0xFF101720))
        else listOf(Color(0xFFF3FAFF), Color(0xFFDDEEFF), Color(0xFFF0F6FF))
    val media = snapshot.media
    val busy = media.stopBusy || snapshot.connection.phase == LinkPhase.Stopping && snapshot.connection.busy
    val peer = media.authorization?.let { auth ->
        auth.tailnet?.peerName?.takeIf { it.isNotBlank() }?.let(::tailscaleDisplayName)
            ?: snapshot.account.servers[auth.profileId]?.devices?.firstOrNull { it.id == auth.peerDeviceId }?.name
            ?: auth.peerDeviceId
    }.orEmpty()
    val error = media.notice?.message ?: snapshot.connection.notice?.message
    BoxWithConstraints(modifier.fillMaxSize().background(Brush.linearGradient(background))
        .semantics { paneTitle = "被控保护" }, contentAlignment = Alignment.Center) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight)
            .padding(horizontal = 28.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            ProtectionEmblem()
            Spacer(Modifier.height(22.dp))
            ProtectionText("客户端保护已开启", c.onSurface, 25, FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))
            ProtectionText("本机正在接受远程控制，应用配置已锁定", muted, 14)
            Spacer(Modifier.height(28.dp))
            Box(Modifier.clip(RoundedCornerShape(30.dp)).background(c.primary.copy(alpha = .12f))
                .padding(horizontal = 18.dp, vertical = 10.dp)) {
                ProtectionText(when {
                    media.stopping -> "正在断开远控"
                    media.phase == MediaPhase.HostActive -> "远程连接进行中"
                    media.phase == MediaPhase.AwaitingPermission -> "等待屏幕共享授权"
                    media.phase in listOf(MediaPhase.PreparingHost, MediaPhase.Pairing, MediaPhase.Negotiating) -> "正在建立画面传输"
                    else -> "正在准备被控连接"
                }, c.primary, 14, FontWeight.Medium)
            }
            if (peer.isNotBlank()) {
                Spacer(Modifier.height(18.dp))
                ProtectionText("连接设备：$peer", c.onSurface, 15, FontWeight.Medium)
            }
            Spacer(Modifier.height(26.dp))
            Box(Modifier.widthIn(max = 280.dp).fillMaxWidth().heightIn(min = 48.dp)
                .clip(RoundedCornerShape(14.dp)).background(if (busy) c.primaryDisabled else c.primary)
                .clickable(enabled = !busy, role = Role.Button, onClick = onDisconnect)
                .padding(horizontal = 20.dp, vertical = 13.dp), contentAlignment = Alignment.Center) {
                ProtectionText(if (busy) "正在断开…" else if (media.stopping) "重试断开" else "断开远控",
                    Color.White, 15, FontWeight.Medium)
            }
            Spacer(Modifier.height(14.dp))
            ProtectionText("断开连接后即可修改配置", muted, 12)
            if (error != null) {
                Spacer(Modifier.height(12.dp))
                ProtectionText(error, c.poor, 13)
            }
        }
    }
}

@Composable
private fun ProtectionText(text: String, color: Color, size: Int, weight: FontWeight = FontWeight.Normal) {
    BasicText(text, Modifier.widthIn(max = 480.dp), style = TextStyle(color = color, fontSize = size.sp,
        lineHeight = (size * 1.5f).sp, fontWeight = weight, textAlign = TextAlign.Center))
}
