// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.domain.OfficialQrChallenge
import io.github.chenming0v0.oreach.ui.integration.UiOfficialQrLogin
import io.github.chenming0v0.oreach.ui.integration.officialQrError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlin.math.floor

val LocalDesktopQrEncoder = staticCompositionLocalOf<((String) -> DesktopQrPixels)?> { null }

@Composable
internal fun ColumnScope.DesktopQrLoginContent(
    login: UiOfficialQrLogin,
    encode: (String) -> DesktopQrPixels,
    onBack: () -> Unit,
    onComplete: () -> Unit,
) {
    var generation by remember { mutableIntStateOf(0) }
    var bitmap by remember { mutableStateOf<DesktopQrPixels?>(null) }
    var code by remember { mutableStateOf<String?>(null) }
    var remaining by remember { mutableLongStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    val currentOnComplete by rememberUpdatedState(onComplete)
    LaunchedEffect(login, generation) {
        bitmap = null
        code = null
        error = null
        var request: OfficialQrChallenge? = null
        var complete = false
        try {
            val challenge = login.begin()
            request = challenge
            bitmap = encode(challenge.qrText)
            code = challenge.verificationCode
            var secondsToPoll = challenge.pollSeconds
            while (true) {
                remaining = login.remaining(challenge.expiresAt)
                if (remaining == 0L) {
                    error = "二维码已过期，请重新生成。"
                    break
                }
                delay(1_000)
                if (--secondsToPoll == 0L) {
                    if (login.poll(challenge)) {
                        complete = true
                        currentOnComplete()
                        return@LaunchedEffect
                    }
                    secondsToPoll = challenge.pollSeconds
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = officialQrError(failure)
        } finally {
            if (!complete) request?.let(login::discard)
        }
    }
    DialogTitle("扫码登录官方服务器")
    DialogDesc("用已登录官方账号的手机扫一扫，核对后确认。", 4.dp)
    DDialogBody {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val qr = bitmap
            val receipt = error
            when {
                receipt != null -> ErrText(receipt)
                qr == null -> DTxt("正在生成二维码…")
                else -> {
                    DesktopQrImage(qr)
                    DTxt("核对码 ${code.orEmpty()}")
                    DTxt("等待手机确认 · 剩余 $remaining 秒")
                }
            }
        }
    }
    BtnRow {
        DSecondaryButton("返回密码登录", Modifier.weight(1f), onClick = onBack)
        if (error != null) DPrimaryButton("重新生成", Modifier.weight(1f)) { generation++ }
    }
}

@Composable
private fun DesktopQrImage(pixels: DesktopQrPixels) {
    Canvas(Modifier.size(184.dp).background(Color.White)) {
        val cell = floor(size.minDimension / pixels.size)
        val offset = (size.minDimension - cell * pixels.size) / 2f
        for (y in 0 until pixels.size) for (x in 0 until pixels.size) {
            if (pixels.darkAt(x, y)) drawRect(Color.Black, Offset(offset + x * cell, offset + y * cell), Size(cell, cell))
        }
    }
}
