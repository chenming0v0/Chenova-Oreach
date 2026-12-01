// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

@Composable
fun PhoneScanPage(state: PhoneUiState, modal: PhoneModal.Scan) {
    val c = OreachTheme.colors
    Box(
        Modifier.fillMaxSize().background(
            Brush.radialGradient(
                colors = listOf(Color(0xFF1D2434), Color(0xFF0B0D13), Color(0xFF050609)),
                center = Offset(540f, 520f),
                radius = 1300f,
            ),
        ),
    ) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
                PText("扫一扫", PhoneType.cardTitle, Color.White)
                Box(Modifier.align(Alignment.CenterStart).padding(start = 8.dp)) {
                    PhoneIconButton("chev-l", size = 40.dp, iconSize = 26.dp, tint = Color.White) { state.pop() }
                }
            }
            ScanView(modal.found, Modifier.padding(top = 84.dp))
            PText("服务器登录码、电脑上的登录码都能扫", PhoneType.small, Color.White.copy(alpha = 0.72f), Modifier.padding(top = 28.dp))
            Spacer(Modifier.weight(1f))
            if (!modal.found) {
                Row(
                    Modifier.padding(bottom = 76.dp),
                    horizontalArrangement = Arrangement.spacedBy(76.dp),
                ) {
                    ScanTool("bolt", "手电筒") { state.toast("「手电筒」在原型里没有展开") }
                    ScanTool("image", "相册") { state.toast("「相册」在原型里没有展开") }
                }
            } else {
                Spacer(Modifier.height(120.dp))
            }
        }
        if (modal.found) {
            ScanPreview(state, modal)
        }
    }
}

@Composable
private fun ScanView(found: Boolean, modifier: Modifier = Modifier) {
    val c = OreachTheme.colors
    val transition = rememberInfiniteTransition(label = "scan")
    val sweep by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Restart),
        label = "sweep",
    )
    val drift by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(5000, easing = LinearEasing), RepeatMode.Reverse),
        label = "drift",
    )
    Box(modifier.size(236.dp)) {
        Box(
            Modifier.padding(40.dp).fillMaxSize()
                .graphicsLayer {
                    rotationZ = -4f + drift * 2f
                    translationX = drift * 4.dp.toPx()
                    translationY = -drift * 3.dp.toPx()
                }
                .clip(RoundedCornerShape(10.dp)).background(Color(0xFFF4F5F7))
                .padding(12.dp),
        ) {
            Canvas(Modifier.fillMaxSize()) {
                drawQrCode(Color(0xFF14161C))
            }
        }
        if (!found) {
            Canvas(Modifier.fillMaxSize().padding(10.dp)) {
                val y = size.height * sweep
                drawLine(
                    Brush.horizontalGradient(listOf(Color.Transparent, c.primary, Color(0xFF9CC2FF), c.primary, Color.Transparent)),
                    Offset(0f, y), Offset(size.width, y), strokeWidth = 2.dp.toPx(),
                )
                drawLine(
                    c.primary.copy(alpha = 0.35f),
                    Offset(0f, y), Offset(size.width, y), strokeWidth = 8.dp.toPx(),
                )
            }
        } else {
            Box(Modifier.align(Alignment.Center).size(54.dp).clip(CircleShape).background(Color(0xFF2FC46B)), contentAlignment = Alignment.Center) {
                PhoneIcon("check", 26.dp, Color.White, 2.6f)
            }
        }
        ScanCorners()
    }
}

@Composable
private fun ScanCorners() {
    val c = OreachTheme.colors
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val corner = 26.dp.toPx()
        val stroke = 3.dp.toPx()
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(c.primary, Offset(x1, y1), Offset(x2, y2), stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        line(0f, 0f, corner, 0f); line(0f, 0f, 0f, corner)
        line(w, 0f, w - corner, 0f); line(w, 0f, w, corner)
        line(0f, h, corner, h); line(0f, h, 0f, h - corner)
        line(w, h, w - corner, h); line(w, h, w, h - corner)
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawQrCode(dotColor: Color) {
    val n = 21
    val cell = size.minDimension / n
    val corners = listOf(0 to 0, n - 7 to 0, 0 to n - 7)
    fun inCorner(x: Int, y: Int) = corners.any { (cx, cy) -> x >= cx - 1 && x <= cx + 7 && y >= cy - 1 && y <= cy + 7 }
    var seed = 7
    fun rnd(): Float {
        seed = (seed * 1103515245 + 12345) and 0x7fffffff
        return seed / 2147483647f
    }
    repeat(n) { y ->
        repeat(n) { x ->
            if (!inCorner(x, y) && rnd() > 0.52f) {
                drawRect(dotColor, Offset(x * cell, y * cell), Size(cell, cell))
            }
        }
    }
    corners.forEach { (cx, cy) ->
        drawRect(dotColor, Offset(cx * cell, cy * cell), Size(7 * cell, 7 * cell))
        drawRect(Color(0xFFF4F5F7), Offset((cx + 1) * cell, (cy + 1) * cell), Size(5 * cell, 5 * cell))
        drawRect(dotColor, Offset((cx + 2) * cell, (cy + 2) * cell), Size(3 * cell, 3 * cell))
    }
}

@Composable
private fun ScanTool(icon: String, label: String, onClick: () -> Unit) {
    Pressable(Modifier, scale = 0.93f, onClick = onClick) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(54.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.13f)), contentAlignment = Alignment.Center) {
                PhoneIcon(icon, 22.dp, Color.White, 1.7f)
            }
            Spacer(Modifier.height(8.dp))
            PText(label, PhoneType.caption, Color.White.copy(alpha = 0.8f))
        }
    }
}

@Composable
private fun ScanPreview(state: PhoneUiState, modal: PhoneModal.Scan) {
    val c = OreachTheme.colors
    val desktop = modal.kind == "desktop"
    val shown = state.shownIdentity()
    Column(
        Modifier.fillMaxSize().padding(start = 12.dp, end = 12.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.Bottom,
    ) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(30.dp)).background(c.dialog).padding(top = 24.dp, bottom = 20.dp),
        ) {
            DialogTitle(if (desktop) "扫到电脑端登录码" else "扫到服务器登录码")
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp).clip(RoundedCornerShape(18.dp)).background(c.surface3)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (desktop) {
                    Box(Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(c.srcOfficial), contentAlignment = Alignment.Center) {
                        PhoneIcon("win", 16.dp, Color.White, 1.8f)
                    }
                } else {
                    SourceSquare(SourceKind.Server, 30.dp)
                }
                Column(Modifier.weight(1f)) {
                    PText(
                        if (desktop) "CHENGMING-PC" else state.sampleCred.third,
                        PhoneType.rowTitle, maxLines = 1,
                    )
                    PText(
                        if (desktop) (shown?.let { "将登录为 ${it.name}" } ?: "手机上还没有登录")
                        else state.hostOf(state.sampleCred.first),
                        PhoneType.small, c.onSurface2, maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            DialogButtons {
                if (desktop) {
                    PhoneButton("取消", Modifier.weight(1f), primary = false) { state.pop() }
                    if (shown != null) {
                        PhoneButton("确认登录", Modifier.weight(1f)) {
                            state.pop()
                            state.toast("已在 CHENGMING-PC 上登录")
                        }
                    } else {
                        PhoneButton("去登录", Modifier.weight(1f)) {
                            state.closeAll()
                            state.push(PhoneModal.LoginPick())
                        }
                    }
                } else {
                    PhoneButton("重新扫描", Modifier.weight(1f), primary = false) {
                        state.pop()
                        state.openScan(modal.kind)
                    }
                    PhoneButton("添加服务器", Modifier.weight(1f)) {
                        state.pop()
                        state.push(
                            PhoneModal.AddServer().apply {
                                step = 2
                                url = state.sampleCred.first
                                fp = state.sampleCred.second
                                name = state.sampleCred.third
                                pwd = ""
                            },
                        )
                    }
                }
            }
        }
    }
}
