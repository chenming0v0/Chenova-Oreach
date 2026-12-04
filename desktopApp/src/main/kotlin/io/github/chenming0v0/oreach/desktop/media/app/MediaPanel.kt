// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.desktop.media.client.DesktopMediaView
import io.github.chenming0v0.oreach.ffi.MediaAuthorizationPhase
import io.github.chenming0v0.oreach.ffi.PlatformMediaRole
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun MediaPanel(controller: MediaSessionController, configurationError: String?, fullscreen: () -> Unit) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(controller) { controller.load() }
    Row(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.background).padding(20.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        Column(Modifier.width(340.dp).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("远程画面", fontSize = 26.sp)
            configurationError?.let { MediaCard("媒体组件尚未就绪") { Text(it) } }
            MediaCard("本机设备身份") {
                Text("请与伙伴分别核对双方的身份公钥。")
                SelectionContainer { Text(controller.identity, modifier = Modifier.testTag("media-local-key")) }
            }
            MediaConnectionForm(controller, configurationError == null)
            MediaCard("本次连接") {
                val authorization = controller.authorization
                Text(when (authorization?.phase) {
                    MediaAuthorizationPhase.LISTENING -> "正在等待伙伴连接"
                    MediaAuthorizationPhase.CONNECTING -> "正在验证对方设备身份"
                    MediaAuthorizationPhase.PREPARING -> if (authorization.role == PlatformMediaRole.CLIENT) "等待对方准备桌面" else "正在准备连接"
                    MediaAuthorizationPhase.FAILED -> "连接失败，请停止后重试"
                    MediaAuthorizationPhase.STOPPING -> "正在停止并回收资源"
                    else -> controller.observation.label
                }, modifier = Modifier.testTag("media-status"))
                authorization?.peerDeviceId?.let { Text("已核验设备：$it") }
                authorization?.invitation?.let { invite ->
                    var reveal by remember(invite) { mutableStateOf(false) }
                    MediaButton(if (reveal) "隐藏邀请" else "查看并复制邀请", "media-show-invite") { reveal = !reveal }
                    if (reveal) SelectionContainer { Text(invite, modifier = Modifier.testTag("media-invite-value")) }
                }
                if (controller.observation.phase == "pairing") Text("正在通过本次授权通道完成 PIN 配对，请稍候。")
                controller.notice?.let { Text(it, modifier = Modifier.testTag("media-error"), color = MiuixTheme.colorScheme.error) }
                controller.observation.error?.let { Text(it, color = MiuixTheme.colorScheme.error) }
                MediaButton(if (controller.stopping) "正在回收…" else "取消连接 / 停止并重试", "media-stop", controller.canStop && !controller.stopping) {
                    scope.launch { runCatching { controller.stop() } }
                }
            }
            Text("Tailscale 远程画面尚未开放。本页使用双方明确批准的手动邀请。", fontSize = 13.sp)
        }
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MediaButton("全屏 / 返回窗口", "media-fullscreen", onClick = fullscreen)
                var textMode by remember(controller.lifecycle) { mutableStateOf(false) }
                MediaButton(if (textMode) "切换键盘模式" else "切换中文输入", "media-ime", controller.observation.firstFrame) {
                    textMode = !textMode
                    controller.lifecycle?.input?.setTextMode(textMode)
                }
                var relative by remember(controller.lifecycle) { mutableStateOf(false) }
                MediaButton(if (relative) "绝对鼠标" else "相对鼠标", "media-relative", controller.observation.firstFrame) {
                    relative = !relative
                    controller.lifecycle?.input?.setRelativeMouse(relative)
                }
            }
            val lifecycle = controller.lifecycle
            if (lifecycle != null) {
                DesktopMediaView(lifecycle, controller::rememberCanvas, Modifier.fillMaxWidth().weight(1f).testTag("media-canvas"))
            } else MediaCard("画面区域") {
                Text("选择控制对方或共享本机，核对设备身份后开始连接。")
                Text("画面呈现后，这里会显示实际连接状态。")
            }
            Text(controller.observation.label, modifier = Modifier.testTag("media-frame-status"))
            Text("已呈现 ${controller.observation.frames} 帧", modifier = Modifier.testTag("media-frame-count"), fontSize = 13.sp)
        }
    }
}

@Composable
internal fun MediaCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(cornerRadius = 24.dp, insideMargin = PaddingValues(20.dp), modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { Text(title, fontSize = 18.sp); content() }
    }
}
@Composable
internal fun MediaButton(text: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp).testTag(tag)) { Text(text) }
}
@Composable
internal fun MediaField(label: String, value: String, tag: String, enabled: Boolean, secret: Boolean = false, changed: (String) -> Unit) {
    TextField(value = value, onValueChange = changed, label = label, enabled = enabled, singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        modifier = Modifier.fillMaxWidth().testTag(tag))
}
