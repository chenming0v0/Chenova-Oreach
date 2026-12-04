// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.runtime.*
import io.github.chenming0v0.oreach.domain.OfficialQrPreview
import io.github.chenming0v0.oreach.ui.integration.UiRuntime
import io.github.chenming0v0.oreach.ui.integration.officialQrError
import io.github.chenming0v0.oreach.ui.scan.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun PhoneScanPage(state: PhoneUiState, modal: PhoneModal.Scan) {
    val camera = LocalScanCamera.current
    val login = (state.actions as? UiRuntime)?.officialQrLogin
    val scope = rememberCoroutineScope()
    var result by remember(modal) { mutableStateOf<ScanResult?>(null) }
    var notice by remember(modal) { mutableStateOf<String?>(if (camera == null) "当前平台没有可用的摄像头扫描入口" else null) }
    var preview by remember(modal) { mutableStateOf<OfficialQrPreview?>(null) }
    var approving by remember(modal) { mutableStateOf(false) }
    var epoch by remember(modal) { mutableIntStateOf(0) }
    var active by remember(modal) { mutableStateOf(true) }
    DisposableEffect(modal) { onDispose { active = false } }
    val desktop = (result as? ScanResult.Desktop)?.code
    val officialAccount = state.officialAccount.takeIf { state.officialLoggedIn }
    LaunchedEffect(desktop, officialAccount, login) {
        preview = null
        if (desktop == null) return@LaunchedEffect
        notice = null
        if (login == null) {
            notice = "当前构建未配置官方扫码登录。"
        } else if (officialAccount != null) {
            try {
                preview = login.preview(desktop.requestId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                notice = officialQrError(error)
            }
        }
    }
    LaunchedEffect(preview) {
        val shown = preview ?: return@LaunchedEffect
        val remaining = login?.remaining(shown.expiresAt) ?: return@LaunchedEffect
        kotlinx.coroutines.delay(remaining * 1_000)
        if (preview == shown) {
            preview = null
            notice = "扫码请求已过期，请在电脑上重新生成。"
        }
    }
    ScanScreen(
        result = result,
        loggedInName = officialAccount,
        notice = notice,
        desktopPreview = preview?.let { ScanDesktopPreview(it.deviceName, it.username, it.verificationCode) },
        desktopApproving = approving,
        desktopLoginAvailable = login != null,
        cameraContent = { modifier ->
            if (result == null && camera != null) key(epoch) {
                val request = epoch
                camera(modifier, { raw ->
                    if (active && request == epoch && result == null) {
                        val parsed = parseScanResult(raw)
                        if (parsed != null) { result = parsed; notice = null }
                        else notice = "请扫描服务器登录码或官方电脑登录码。"
                    }
                }, { error -> if (active && request == epoch) notice = error })
            }
        },
        onClose = { active = false; state.pop() },
        onRescan = { epoch++; result = null; notice = null; preview = null },
        onNeedLogin = { active = false; state.closeAll(); state.push(PhoneModal.LoginOfficial()) },
        onConfirmedServer = { code ->
            active = false
            state.pop()
            state.push(PhoneModal.AddServer().apply {
                url = code.url; fp = code.fingerprint; name = code.name; step = 2
            })
        },
        onConfirmedDesktop = { code ->
            val shown = preview?.takeIf { it.requestId == code.requestId }
            if (shown != null && login != null && !approving) {
                approving = true
                scope.launch {
                    try {
                        login.approve(shown)
                        if (active) { active = false; state.pop(); state.toast("已确认电脑登录，请返回电脑") }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        if (active) notice = officialQrError(error)
                    } finally { approving = false }
                }
            }
        },
        onUnavailableTool = { notice = "$it 功能尚未开放" },
    )
}
