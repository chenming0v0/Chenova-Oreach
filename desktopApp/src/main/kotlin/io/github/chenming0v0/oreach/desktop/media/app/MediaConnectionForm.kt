// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.app

import androidx.compose.runtime.*
import io.github.chenming0v0.oreach.ffi.PlatformMediaRole
import kotlinx.serialization.json.*
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun MediaConnectionForm(controller: MediaSessionController, configured: Boolean) {
    var role by remember { mutableStateOf(PlatformMediaRole.CLIENT) }
    var peer by remember { mutableStateOf("") }
    var invitation by remember { mutableStateOf("") }
    var advertise by remember { mutableStateOf("") }
    var confirmed by remember { mutableStateOf(false) }
    var audio by remember { mutableStateOf(false) }
    var allowInput by remember { mutableStateOf(false) }
    var displayId by remember { mutableStateOf("") }
    val editable = controller.canBegin
    LaunchedEffect(editable) { if (editable) confirmed = false }
    val caps = controller.capabilities?.get(if (role == PlatformMediaRole.HOST) "host" else "client")?.jsonObject
    val available = caps?.get("available")?.jsonPrimitive?.boolean == true
    MediaCard("连接设置") {
        MediaButton(if (role == PlatformMediaRole.CLIENT) "当前：控制对方 · 切换共享本机" else "当前：共享本机 · 切换控制对方", "media-role", editable) {
            role = if (role == PlatformMediaRole.CLIENT) PlatformMediaRole.HOST else PlatformMediaRole.CLIENT
            confirmed = false
        }
        MediaField("对方的设备身份公钥", peer, "media-peer-key", editable) { peer = it; confirmed = false }
        if (role == PlatformMediaRole.CLIENT) {
            MediaField("对方提供的媒体邀请", invitation, "media-invitation", editable, secret = true) { invitation = it; confirmed = false }
            Text("画面：1280 × 720 · 30 帧 · H.264")
        } else {
            MediaField("伙伴可访问的本机 IP", advertise, "media-advertise", editable) { advertise = it; confirmed = false }
            caps?.get("displays")?.jsonArray?.forEach { item ->
                val display = item.jsonObject
                val id = display.getValue("display_id").jsonPrimitive.content
                MediaButton((if (displayId == id) "✓ " else "") + (display.text("name") ?: id), "media-display-$id", editable) { displayId = id; confirmed = false }
            }
            MediaButton(if (allowInput) "✓ 允许伙伴操作键鼠" else "允许伙伴操作键鼠", "media-allow-input", editable) { allowInput = !allowInput; confirmed = false }
            Text("允许键鼠控制后，对方也能操作任务管理器等管理员窗口。锁屏或进入 UAC 安全桌面会结束共享。")
        }
        MediaButton(if (audio) "声音：开启" else "声音：静音", "media-audio", editable) { audio = !audio; confirmed = false }
        MediaButton(if (confirmed) "✓ 已核对并批准本次连接" else "我已核对身份，批准本次连接", "media-confirm", editable && peer.isNotBlank()) { confirmed = !confirmed }
        if (!available) Text(caps?.get("reason")?.takeUnless { it is JsonNull }?.jsonObject?.text("detail") ?: "正在读取本机媒体能力。")
        MediaButton(if (role == PlatformMediaRole.HOST) "允许本次协助并创建邀请" else "批准并连接远程画面", "media-connect",
            editable && configured && available && confirmed && (if (role == PlatformMediaRole.CLIENT) invitation.isNotBlank() else displayId.isNotBlank())) {
            val options = buildJsonObject {
                put("audio", if (audio) "stereo" else "muted")
                if (role == PlatformMediaRole.HOST) {
                    put("display_id", displayId); put("capture_id", JsonNull); put("allow_input", allowInput)
                } else {
                    put("width", 1280); put("height", 720); put("fps", 30); put("bitrate_kbps", 8000)
                    put("codec", "h264"); put("bit_depth", 8); put("hdr", false); put("packet_size", 1024)
                }
            }.toString()
            controller.begin(role, peer, confirmed, invitation, advertise, options)
            confirmed = false
        }
    }
}
