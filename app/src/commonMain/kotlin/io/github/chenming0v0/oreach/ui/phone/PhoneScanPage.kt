// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.runtime.*
import io.github.chenming0v0.oreach.ui.scan.*

@Composable
fun PhoneScanPage(state: PhoneUiState, modal: PhoneModal.Scan) {
    val camera = LocalScanCamera.current
    var result by remember(modal) { mutableStateOf<ScanResult?>(null) }
    var notice by remember(modal) { mutableStateOf<String?>(if (camera == null) "当前平台没有可用的摄像头扫描入口" else null) }
    var epoch by remember(modal) { mutableStateOf(0) }
    var active by remember(modal) { mutableStateOf(true) }
    DisposableEffect(modal) { onDispose { active = false } }
    ScanScreen(
        result = result,
        loggedInName = state.shownIdentity()?.name,
        notice = notice,
        cameraContent = { modifier ->
            if (result == null && camera != null) key(epoch) {
                val request = epoch
                camera(modifier, { raw ->
                    if (active && request == epoch && result == null) {
                        val parsed = runCatching { parseScanServerCode(raw) }.getOrNull()
                        if (parsed != null) { result = ScanResult.Server(parsed); notice = null }
                        else notice = "未识别为完整服务器凭证，请扫描部署端的 HTTPS 地址和证书指纹"
                    }
                }, { error -> if (active && request == epoch) notice = error })
            }
        },
        onClose = { active = false; state.pop() },
        onRescan = { epoch++; result = null; notice = null },
        onNeedLogin = { active = false; state.closeAll(); state.push(PhoneModal.LoginPick()) },
        onConfirmedServer = { code ->
            active = false
            state.pop()
            state.push(PhoneModal.AddServer().apply {
                url = code.url; fp = code.fingerprint; name = code.name; step = 2
            })
        },
        onConfirmedDesktop = { notice = "当前服务器尚未提供电脑二维码登录授权" },
        onUnavailableTool = { notice = "$it 功能尚未开放" },
    )
}
