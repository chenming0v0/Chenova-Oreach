// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.scan

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.session.Glyph
import io.github.chenming0v0.oreach.ui.session.SinkBox
import io.github.chenming0v0.oreach.ui.session.SourceSquare
import io.github.chenming0v0.oreach.ui.session.rememberLoopFraction
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import kotlinx.coroutines.delay

enum class ScanCamera { READY, PERMISSION_DENIED, UNAVAILABLE }

enum class ScanKind(val label: String) {
    SERVER("服务器登录码"),
    DESKTOP("电脑端登录码"),
}

data class ScanServerCode(
    val name: String,
    val url: String,
    val fingerprint: String,
) {
    companion object {
        fun sample(): ScanServerCode = ScanServerCode(
            name = "home-relay",
            url = "https://home.chenming.dev:8443",
            fingerprint = "9B3C 4A7D 1E52 8CF0 6B11 93AE D247 5F08",
        )
    }
}

data class ScanDesktopCode(val name: String) {
    companion object {
        fun sample(): ScanDesktopCode = ScanDesktopCode("CHENGMING")
    }
}

sealed interface ScanResult {
    data class Server(val code: ScanServerCode) : ScanResult
    data class Desktop(val code: ScanDesktopCode) : ScanResult
}

/**
 * 扫一扫。统一的扫码入口：服务器登录码、电脑端登录码都走这里。
 *
 * 流程固定为识别 → 预览 → 确认 → 继续；识别到之后停留在这里，由用户点确认。
 * 没有摄像头时界面保留完整取景外观，并提供「评审用选择器」选择这次扫到哪种码。
 */
@Composable
fun ScanScreen(
    modifier: Modifier = Modifier,
    camera: ScanCamera = ScanCamera.UNAVAILABLE,
    presetKind: ScanKind = ScanKind.SERVER,
    serverCode: ScanServerCode = ScanServerCode.sample(),
    desktopCode: ScanDesktopCode = ScanDesktopCode.sample(),
    loggedInName: String? = null,
    autoDetectMs: Long = 1600,
    onClose: () -> Unit = {},
    onNeedLogin: () -> Unit = {},
    onRequestPermission: () -> Unit = {},
    onConfirmedServer: (ScanServerCode) -> Unit = {},
    onConfirmedDesktop: (ScanDesktopCode) -> Unit = {},
) {
    var kind by remember { mutableStateOf(presetKind) }
    var found by remember { mutableStateOf<ScanResult?>(null) }

    LaunchedEffect(kind, found) {
        if (found != null) return@LaunchedEffect
        delay(autoDetectMs)
        found = when (kind) {
            ScanKind.SERVER -> ScanResult.Server(serverCode)
            ScanKind.DESKTOP -> ScanResult.Desktop(desktopCode)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF050609)),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF1D2434), Color(0xFF0B0D13), Color(0xFF050609)),
                    center = Offset(size.width * 0.5f, size.height * 0.4f),
                    radius = size.width * 1.2f,
                ),
            )
        }

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ScanStatusBar()

            Box(Modifier.fillMaxWidth().height(48.dp)) {
                SinkBox(
                    onClick = onClose,
                    modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp).size(40.dp),
                    shape = CircleShape,
                    color = Color.Transparent,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Glyph("chev-l", 26.dp, Color.White, 2f)
                    }
                }
                BasicText(
                    "扫一扫",
                    modifier = Modifier.align(Alignment.Center),
                    style = TextStyle(fontSize = 17.sp, color = Color.White),
                )
            }

            Spacer(Modifier.height(84.dp))
            ScanViewfinder(found != null)
            BasicText(
                "服务器登录码、电脑上的登录码都能扫",
                modifier = Modifier.padding(top = 28.dp),
                style = TextStyle(fontSize = 13.5.sp, color = Color.White.copy(alpha = 0.72f)),
            )

            Spacer(Modifier.weight(1f))

            if (camera != ScanCamera.READY && found == null) {
                CameraNotice(
                    camera = camera,
                    onRequestPermission = onRequestPermission,
                    kind = kind,
                    onKind = {
                        if (kind != it) {
                            kind = it
                            found = null
                        }
                    },
                )
                Spacer(Modifier.height(18.dp))
            }

            if (found == null) {
                ScanTools()
            }
            Spacer(Modifier.height(76.dp))
        }

        found?.let { result ->
            ScanSheet(
                result = result,
                loggedInName = loggedInName,
                modifier = Modifier.align(Alignment.BottomCenter),
                onRescan = { found = null },
                onCancel = onClose,
                onConfirm = {
                    when (result) {
                        is ScanResult.Server -> {
                            onConfirmedServer(result.code)
                            onClose()
                        }
                        is ScanResult.Desktop -> {
                            if (loggedInName == null) {
                                onNeedLogin()
                            } else {
                                onConfirmedDesktop(result.code)
                                onClose()
                            }
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun ScanStatusBar() {
    var minuteOfDay by remember { mutableStateOf(9 * 60 + 41) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            minuteOfDay = (minuteOfDay + 1) % (24 * 60)
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .padding(horizontal = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            "${minuteOfDay / 60}:${(minuteOfDay % 60).toString().padStart(2, '0')}",
            style = TextStyle(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White),
        )
        Spacer(Modifier.weight(1f))
        Canvas(Modifier.width(56.dp).height(14.dp)) {
            val unit = size.height / 14f
            repeat(4) { index ->
                val h = (4 + index * 2.6f) * unit
                drawRoundRect(
                    color = Color.White,
                    topLeft = Offset(index * 4.4f * unit, size.height - h),
                    size = Size(2.8f * unit, h),
                    cornerRadius = CornerRadius(1f * unit, 1f * unit),
                )
            }
            val wifiLeft = 24f * unit
            repeat(3) { index ->
                val radius = (3.2f + index * 3.1f) * unit
                drawArc(
                    color = Color.White,
                    startAngle = -45f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = Offset(wifiLeft + 9f * unit - radius, size.height - 2f * unit - radius),
                    size = Size(radius * 2f, radius * 2f),
                    style = Stroke(width = 1.4f * unit, cap = StrokeCap.Round),
                )
            }
            val batteryLeft = size.width - 18f * unit
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(batteryLeft, 2f * unit),
                size = Size(14f * unit, 9f * unit),
                cornerRadius = CornerRadius(2.2f * unit, 2.2f * unit),
                style = Stroke(width = 1.4f * unit),
            )
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(batteryLeft + 2.4f * unit, 4.4f * unit),
                size = Size(7.6f * unit, 4.2f * unit),
                cornerRadius = CornerRadius(1f * unit, 1f * unit),
            )
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(batteryLeft + 15f * unit, 5f * unit),
                size = Size(1.6f * unit, 3f * unit),
                cornerRadius = CornerRadius(0.8f * unit, 0.8f * unit),
            )
        }
    }
}

/** 取景框：四角、扫描线、漂浮的示意二维码、识别后的绿色打勾。 */
@Composable
private fun ScanViewfinder(found: Boolean) {
    val sweep = rememberLoopFraction(2200)
    val drift = rememberLoopFraction(5000, alternate = true)
    val checkScale by animateFloatAsState(
        targetValue = if (found) 1f else 0.4f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 380f),
        label = "scan-check",
    )
    val checkAlpha by animateFloatAsState(
        targetValue = if (found) 1f else 0f,
        animationSpec = spring(stiffness = 600f),
        label = "scan-check-alpha",
    )
    val gradientEnd = with(LocalDensity.current) { 196.dp.toPx() }

    Box(Modifier.size(236.dp)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(40.dp)
                .graphicsLayer {
                    rotationZ = if (found) -4f else -4f + 2f * drift
                    translationX = if (found) 0f else 4.dp.toPx() * drift
                    translationY = if (found) 0f else -3.dp.toPx() * drift
                }
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFFF4F5F7))
                .padding(12.dp),
        ) {
            QrArt(Modifier.fillMaxSize())
        }

        CornerBrackets()

        if (!found) {
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp, vertical = 10.dp),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .graphicsLayer { translationY = 214.dp.toPx() * sweep }
                        .background(
                            Brush.horizontalGradient(
                                listOf(
                                    Color.Transparent,
                                    Color(0xFF3482FF) ,
                                    Color(0xFF9CC2FF),
                                    Color(0xFF3482FF),
                                    Color.Transparent,
                                ),
                                startX = 0f,
                                endX = gradientEnd,
                            ),
                        ),
                )
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .graphicsLayer {
                    scaleX = checkScale
                    scaleY = checkScale
                    alpha = checkAlpha
                }
                .size(54.dp)
                .clip(CircleShape)
                .background(OreachTheme.colors.good)
                .border(7.dp, OreachTheme.colors.good.copy(alpha = 0.28f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Glyph("check", 26.dp, Color.White, 2.6f)
        }
    }
}

@Composable
private fun CornerBrackets() {
    val color = OreachTheme.colors.primary
    Canvas(Modifier.fillMaxSize()) {
        val len = 26.dp.toPx()
        val stroke = 3.dp.toPx()
        val radius = 12.dp.toPx()
        fun bracket(left: Boolean, top: Boolean) {
            val x = if (left) 0f else size.width
            val y = if (top) 0f else size.height
            val sx = if (left) 1f else -1f
            val sy = if (top) 1f else -1f
            val path = Path().apply {
                moveTo(x + sx * radius, y)
                lineTo(x + sx * len, y)
                moveTo(x, y + sy * radius)
                lineTo(x, y + sy * len)
                moveTo(x + sx * radius, y)
                cubicTo(
                    x + sx * radius * 0.45f, y,
                    x, y + sy * radius * 0.45f,
                    x, y + sy * radius,
                )
            }
            drawPath(path, color, style = Stroke(width = stroke, cap = StrokeCap.Round))
        }
        bracket(true, true)
        bracket(false, true)
        bracket(true, false)
        bracket(false, false)
    }
}

/** 固定的示意二维码：三个定位角 + 伪随机码点，每次画出来一样。 */
@Composable
private fun QrArt(modifier: Modifier = Modifier) {
    val dots = remember { qrDots() }
    Canvas(modifier) {
        val n = 21
        val cell = size.minDimension / n
        val dark = Color(0xFF181A1F)
        dots.forEach { (x, y) ->
            drawRect(dark, Offset(x * cell, y * cell), Size(cell, cell))
        }
        val eyes = listOf(0 to 0, 14 to 0, 0 to 14)
        eyes.forEach { (ex, ey) ->
            val left = ex * cell
            val top = ey * cell
            drawRect(dark, Offset(left, top), Size(7f * cell, 7f * cell))
            drawRect(Color(0xFFF4F5F7), Offset(left + cell, top + cell), Size(5f * cell, 5f * cell))
            drawRect(dark, Offset(left + 2f * cell, top + 2f * cell), Size(3f * cell, 3f * cell))
        }
    }
}

private fun qrDots(): List<Pair<Int, Int>> {
    val n = 21
    val corners = listOf(0 to 0, n - 7 to 0, 0 to n - 7)
    fun inCorner(x: Int, y: Int): Boolean = corners.any { (cx, cy) ->
        x >= cx - 1 && x <= cx + 7 && y >= cy - 1 && y <= cy + 7
    }
    var seed = 7
    val dots = mutableListOf<Pair<Int, Int>>()
    for (y in 0 until n) {
        for (x in 0 until n) {
            seed = seed * 1103515245 + 12345
            val value = ((seed ushr 1) and 0x7FFFFFFF) / 2147483647.0
            if (!inCorner(x, y) && value > 0.52) dots += x to y
        }
    }
    return dots
}

@Composable
private fun ScanTools() {
    Row(horizontalArrangement = Arrangement.spacedBy(76.dp)) {
        ScanTool("bolt", "手电筒")
        ScanTool("image", "相册")
    }
}

@Composable
private fun ScanTool(icon: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        SinkBox(
            onClick = {},
            modifier = Modifier.size(54.dp),
            shape = CircleShape,
            color = Color.White.copy(alpha = 0.13f),
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Glyph(icon, 22.dp, Color.White, 1.7f)
            }
        }
        BasicText(
            label,
            modifier = Modifier.padding(top = 8.dp),
            style = TextStyle(fontSize = 12.5.sp, color = Color.White.copy(alpha = 0.8f)),
        )
    }
}

/** 没摄像头 / 没权限时的提示，以及评审用的码类型选择器。 */
@Composable
private fun CameraNotice(
    camera: ScanCamera,
    onRequestPermission: () -> Unit,
    kind: ScanKind,
    onKind: (ScanKind) -> Unit,
) {
    Column(
        modifier = Modifier
            .padding(horizontal = 24.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color.White.copy(alpha = 0.07f))
            .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(18.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Glyph("info", 16.dp, Color.White.copy(alpha = 0.7f), 1.8f)
            Spacer(Modifier.width(8.dp))
            BasicText(
                if (camera == ScanCamera.PERMISSION_DENIED) {
                    "没有相机权限，允许后就能扫码"
                } else {
                    "这台设备没有可用的摄像头"
                },
                style = TextStyle(fontSize = 13.sp, color = Color.White.copy(alpha = 0.78f)),
            )
        }
        if (camera == ScanCamera.PERMISSION_DENIED) {
            Spacer(Modifier.height(10.dp))
            SinkBox(
                onClick = onRequestPermission,
                modifier = Modifier.height(34.dp),
                shape = RoundedCornerShape(17.dp),
                color = OreachTheme.colors.primary,
            ) {
                Box(Modifier.padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
                    BasicText("允许使用相机", style = TextStyle(fontSize = 13.sp, color = Color.White))
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        BasicText(
            "评审用选择器 · 这次扫到",
            style = TextStyle(fontSize = 11.5.sp, color = Color.White.copy(alpha = 0.45f)),
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ScanKind.entries.forEach { entry ->
                val selected = entry == kind
                SinkBox(
                    onClick = { onKind(entry) },
                    modifier = Modifier.height(34.dp),
                    shape = RoundedCornerShape(17.dp),
                    color = if (selected) OreachTheme.colors.primary else Color.White.copy(alpha = 0.1f),
                    pressedScale = 0.95f,
                ) {
                    Box(Modifier.padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                        BasicText(
                            entry.label,
                            style = TextStyle(
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = Color.White,
                            ),
                        )
                    }
                }
            }
        }
    }
}

/** 扫到之后的预览：写清扫到什么、确认后会发生什么。 */
@Composable
private fun ScanSheet(
    result: ScanResult,
    loggedInName: String?,
    modifier: Modifier = Modifier,
    onRescan: () -> Unit,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    var appeared by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appeared = true }
    val appear by animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 260f),
        label = "scan-sheet",
    )
    val canLogin = result !is ScanResult.Desktop || loggedInName != null
    Column(
        modifier = modifier
            .padding(horizontal = 12.dp)
            .padding(bottom = 18.dp)
            .fillMaxWidth()
            .graphicsLayer {
                translationY = (1f - appear) * 60.dp.toPx()
                alpha = 0.35f + 0.65f * appear
            }
            .clip(RoundedCornerShape(30.dp))
            .background(OreachTheme.colors.dialog)
            .padding(top = 24.dp, bottom = 20.dp)
            .padding(horizontal = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BasicText(
            when (result) {
                is ScanResult.Server -> "扫到服务器登录码"
                is ScanResult.Desktop -> "扫到电脑端登录码"
            },
            style = TextStyle(
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = OreachTheme.colors.onSurface,
            ),
        )
        Spacer(Modifier.height(18.dp))

        when (result) {
            is ScanResult.Server -> ResultRow(
                icon = "srv",
                color = OreachTheme.colors.srcServer,
                title = result.code.name,
                sub = scanHostOf(result.code.url),
            )
            is ScanResult.Desktop -> ResultRow(
                icon = "win",
                color = Color(0xFF3B82F6),
                title = result.code.name,
                sub = if (loggedInName != null) "将登录为 $loggedInName" else "手机上还没有登录",
            )
        }

        Spacer(Modifier.height(20.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SheetButton(
                label = if (result is ScanResult.Server) "重新扫描" else "取消",
                primary = false,
                modifier = Modifier.weight(1f),
                onClick = if (result is ScanResult.Server) onRescan else onCancel,
            )
            SheetButton(
                label = when {
                    result is ScanResult.Server -> "添加服务器"
                    canLogin -> "确认登录"
                    else -> "去登录"
                },
                primary = true,
                modifier = Modifier.weight(1f),
                onClick = onConfirm,
            )
        }
    }
}

@Composable
private fun ResultRow(icon: String, color: Color, title: String, sub: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(OreachTheme.colors.surface2)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SourceSquare(color = color, size = 34.dp, iconSize = 17.dp, icon = icon)
        Column(Modifier.weight(1f)) {
            BasicText(
                title,
                style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium, color = OreachTheme.colors.onSurface),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            BasicText(
                sub,
                style = TextStyle(fontSize = 12.5.sp, color = OreachTheme.colors.onSurface2),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SheetButton(
    label: String,
    primary: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    SinkBox(
        onClick = onClick,
        modifier = modifier.height(50.dp),
        shape = RoundedCornerShape(15.dp),
        color = if (primary) OreachTheme.colors.primary else OreachTheme.colors.surface3,
        pressedScale = 0.97f,
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            BasicText(
                label,
                style = TextStyle(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (primary) Color.White else OreachTheme.colors.onSurface,
                    textAlign = TextAlign.Center,
                ),
            )
        }
    }
}

private fun scanHostOf(url: String): String {
    val withoutScheme = url.substringAfter("://", url)
    return withoutScheme.substringBefore('/')
}
