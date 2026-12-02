// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.scan

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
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
import io.github.chenming0v0.oreach.ui.theme.LocalPrototypeMotion
import io.github.chenming0v0.oreach.ui.theme.OreachMotion

/** 保留原型四角与扫描线，取景内容由真实摄像头提供。 */
@Composable
internal fun ScanViewfinder(found: Boolean, cameraContent: @Composable (Modifier) -> Unit) {
    val reduced = LocalPrototypeMotion.current.reduced
    val sweep = if (!found && !reduced) rememberLoopFraction(2200) else 0.5f
    val checkScale by animateFloatAsState(
        targetValue = if (found) 1f else 0.4f,
        animationSpec = if (reduced) snap() else spring(dampingRatio = 0.5f, stiffness = 380f),
        label = "scan-check",
    )
    val checkAlpha by animateFloatAsState(
        targetValue = if (found) 1f else 0f,
        animationSpec = if (reduced) snap() else spring(stiffness = 600f),
        label = "scan-check-alpha",
    )
    Box(Modifier.size(236.dp)) {
        cameraContent(Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)))

        CornerBrackets()

        if (!found) {
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp, vertical = 10.dp),
            ) {
                Canvas(
                    Modifier
                        .fillMaxWidth()
                        .height(14.dp)
                        .graphicsLayer {
                            translationY = (214.dp.toPx() * OreachMotion.cssEaseInOut.transform(sweep)) - 6.dp.toPx()
                            alpha = ((minOf(sweep, 1f - sweep)) / 0.15f).coerceIn(0f, 1f)
                        },
                ) {
                    val blue = Color(0xFF3482FF)
                    drawRoundRect(
                        Brush.horizontalGradient(listOf(Color.Transparent, blue.copy(alpha = .19f), Color.Transparent)),
                        cornerRadius = CornerRadius(7.dp.toPx()),
                    )
                    drawRoundRect(
                        Brush.horizontalGradient(0f to Color.Transparent, .3f to blue, .5f to Color(0xFF9CC2FF), .7f to blue, 1f to Color.Transparent),
                        topLeft = Offset(0f, 6.dp.toPx()), size = Size(size.width, 2.dp.toPx()),
                        cornerRadius = CornerRadius(1.dp.toPx()),
                    )
                }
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
                .size(68.dp)
                .background(OreachTheme.colors.good.copy(alpha = 0.28f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(54.dp).background(OreachTheme.colors.good, CircleShape), contentAlignment = Alignment.Center) {
                Glyph("check", 26.dp, Color.White, 2.6f)
            }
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
