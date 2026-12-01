// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.theme.OreachColors
import io.github.chenming0v0.oreach.ui.theme.OreachMotion
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.theme.buttonShape
import io.github.chenming0v0.oreach.ui.theme.cardShape
import io.github.chenming0v0.oreach.ui.theme.dialogShape
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

object PhoneType {
    val largeTitle = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = 0.5.sp)
    val pageName = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 26.sp, lineHeight = 32.sp)
    val routeName = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 23.sp, lineHeight = 28.sp, letterSpacing = 0.3.sp)
    val dialogTitle = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 24.sp)
    val cardTitle = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 17.sp, lineHeight = 22.sp)
    val rowTitle = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 22.sp)
    val body = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp)
    val bodyTight = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp)
    val small = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 13.5.sp, lineHeight = 20.sp)
    val caption = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 12.5.sp, lineHeight = 18.sp)
    val micro = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 11.5.sp, lineHeight = 14.sp)
    val label = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp)
    val labelMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp)
    val button = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 22.sp)
    val buttonSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 13.5.sp, lineHeight = 18.sp)
    val mono = TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 19.sp)
    val monoLarge = TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Normal, fontSize = 14.5.sp, lineHeight = 26.sp, letterSpacing = 0.5.sp)
    val nav = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 11.5.sp, lineHeight = 14.sp)
}

@Composable
fun PText(
    text: String,
    style: TextStyle = PhoneType.body,
    color: Color = OreachTheme.colors.onSurface,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    textAlign: TextAlign = TextAlign.Start,
) {
    BasicText(
        text = text,
        modifier = modifier,
        style = style.copy(color = color, textAlign = textAlign),
        maxLines = maxLines,
        overflow = overflow,
    )
}

/* ------------------------------------------------------------------ */
/* 手绘图标                                                             */
/* ------------------------------------------------------------------ */

@Composable
fun PhoneIcon(name: String, size: Dp, tint: Color, stroke: Float = 1.8f) {
    Canvas(Modifier.size(size)) {
        drawPhoneIcon(name, tint, stroke)
    }
}

private fun DrawScope.drawPhoneIcon(name: String, tint: Color, strokeWidth: Float) {
    val s = size.minDimension / 24f
    val line = Stroke(width = strokeWidth * s, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun p(x: Float, y: Float) = Offset(x * s, y * s)
    fun lineTo(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(tint, p(x1, y1), p(x2, y2), line.width, StrokeCap.Round)
    fun poly(vararg pts: Float) {
        val path = Path()
        path.moveTo(pts[0] * s, pts[1] * s)
        var i = 2
        while (i + 1 < pts.size) {
            path.lineTo(pts[i] * s, pts[i + 1] * s)
            i += 2
        }
        drawPath(path, tint, style = line)
    }
    fun round(x: Float, y: Float, w: Float, h: Float, r: Float) {
        drawRoundRect(tint, p(x, y), Size(w * s, h * s), CornerRadius(r * s), style = line)
    }
    fun circle(cx: Float, cy: Float, r: Float, filled: Boolean = false) {
        drawCircle(tint, r * s, p(cx, cy), style = if (filled) androidx.compose.ui.graphics.drawscope.Fill else line)
    }
    when (name) {
        "devices" -> {
            round(2f, 4.5f, 13f, 10f, 1.8f); lineTo(5.5f, 18.5f, 11.5f, 18.5f); lineTo(8.5f, 14.5f, 8.5f, 18.5f); round(16.5f, 8f, 5.5f, 11f, 1.4f)
        }
        "assist" -> {
            round(3f, 3f, 8f, 8f, 2.2f); round(13f, 13f, 8f, 8f, 2.2f)
            poly(14f, 7f, 18.5f, 7f, 20f, 8.5f, 20f, 11f); poly(10f, 17f, 5.5f, 17f, 4f, 15.5f, 4f, 13f)
        }
        "server", "srv" -> {
            round(3.5f, 4f, 17f, 7f, 2f); round(3.5f, 13f, 17f, 7f, 2f)
            lineTo(7f, 7.5f, 7.1f, 7.5f); lineTo(7f, 16.5f, 7.1f, 16.5f); lineTo(11f, 7.5f, 17f, 7.5f); lineTo(11f, 16.5f, 17f, 16.5f)
        }
        "me" -> {
            circle(12f, 8f, 4f)
            val path = Path(); path.moveTo(4.5f * s, 20.5f * s)
            path.cubicTo(5.7f * s, 16.9f * s, 8.7f * s, 15f * s, 12f * s, 15f * s)
            path.cubicTo(15.3f * s, 15f * s, 18.3f * s, 16.9f * s, 19.5f * s, 20.5f * s)
            drawPath(path, tint, style = line)
        }
        "chev-r" -> poly(9.5f, 6f, 15.5f, 12f, 9.5f, 18f)
        "chev-l" -> poly(14.5f, 6f, 8.5f, 12f, 14.5f, 18f)
        "chev-d" -> poly(6f, 9.5f, 12f, 15.5f, 18f, 9.5f)
        "chev-u" -> poly(6f, 14.5f, 12f, 8.5f, 18f, 14.5f)
        "scan" -> {
            poly(4f, 8.5f, 4f, 6f, 6f, 4f, 8.5f, 4f); poly(15.5f, 4f, 18f, 4f, 20f, 6f, 20f, 8.5f)
            poly(20f, 15.5f, 20f, 18f, 18f, 20f, 15.5f, 20f); poly(8.5f, 20f, 6f, 20f, 4f, 18f, 4f, 15.5f)
            lineTo(4f, 12f, 20f, 12f)
        }
        "plus" -> { lineTo(12f, 5f, 12f, 19f); lineTo(5f, 12f, 19f, 12f) }
        "check" -> poly(5f, 12.5f, 9.5f, 17f, 19f, 7.5f)
        "close" -> { lineTo(6f, 6f, 18f, 18f); lineTo(18f, 6f, 6f, 18f) }
        "min" -> lineTo(6f, 12f, 18f, 12f)
        "max" -> round(6f, 6f, 12f, 12f, 1.5f)
        "refresh" -> {
            drawArc(tint, -55f, 300f, false, p(3.2f, 3.2f), Size(17.6f * s, 17.6f * s), style = line)
            poly(20f, 5f, 20f, 11f, 14f, 11f)
        }
        "eye" -> {
            val path = Path()
            path.moveTo(2.5f * s, 12f * s)
            path.cubicTo(6f * s, 5.5f * s, 18f * s, 5.5f * s, 21.5f * s, 12f * s)
            path.cubicTo(18f * s, 18.5f * s, 6f * s, 18.5f * s, 2.5f * s, 12f * s)
            drawPath(path, tint, style = line); circle(12f, 12f, 3f)
        }
        "eye-off" -> {
            poly(3f, 3f, 21f, 21f)
            val path = Path(); path.moveTo(10.6f * s, 5.6f * s)
            path.cubicTo(11.1f * s, 5.5f * s, 11.5f * s, 5.5f * s, 12f * s, 5.5f * s)
            path.cubicTo(18f * s, 5.5f * s, 21.5f * s, 12f * s, 21.5f * s, 12f * s)
            path.cubicTo(20.6f * s, 13.7f * s, 19.5f * s, 15.1f * s, 18.3f * s, 16f)
            drawPath(path, tint, style = line)
            val path2 = Path(); path2.moveTo(6.4f * s, 6.5f * s)
            path2.cubicTo(3.9f * s, 8.2f * s, 2.5f * s, 12f * s, 2.5f * s, 12f * s)
            path2.cubicTo(6f * s, 18.5f * s, 12f * s, 18.5f * s, 12f * s, 18.5f * s)
            path2.cubicTo(13.6f * s, 18.5f * s, 15.1f * s, 18.1f * s, 16.4f * s, 17.4f)
            drawPath(path2, tint, style = line)
            drawArc(tint, 220f, 110f, false, p(8.4f, 8.4f), Size(7.2f * s, 7.2f * s), style = line)
        }
        "more" -> { circle(12f, 5.5f, 1.4f, true); circle(12f, 12f, 1.4f, true); circle(12f, 18.5f, 1.4f, true) }
        "power" -> {
            lineTo(12f, 3.5f, 12f, 11.5f)
            drawArc(tint, -55f, 290f, false, p(4.5f, 4.5f), Size(15f * s, 15f * s), style = line)
        }
        "folder" -> {
            val path = Path(); path.moveTo(3.5f * s, 7.5f * s)
            path.quadraticBezierTo(3.5f * s, 5.5f * s, 5.5f * s, 5.5f * s)
            path.lineTo(9.5f * s, 5.5f * s); path.lineTo(11.5f * s, 7.5f * s); path.lineTo(18.5f * s, 7.5f * s)
            path.quadraticBezierTo(20.5f * s, 7.5f * s, 20.5f * s, 9.5f * s); path.lineTo(20.5f * s, 17f * s)
            path.quadraticBezierTo(20.5f * s, 19f * s, 18.5f * s, 19f * s); path.lineTo(5.5f * s, 19f * s)
            path.quadraticBezierTo(3.5f * s, 19f * s, 3.5f * s, 17f * s); path.close()
            drawPath(path, tint, style = line); poly(8.5f, 13.5f, 15.5f, 13.5f, 13f, 11f, 15.5f, 13.5f, 13f, 16f)
        }
        "play" -> {
            round(3f, 5f, 18f, 14f, 3f)
            val path = Path(); path.moveTo(10f * s, 9.5f * s); path.lineTo(14.5f * s, 12f * s); path.lineTo(10f * s, 14.5f * s); path.close()
            drawPath(path, tint)
        }
        "terminal" -> { round(3f, 4.5f, 18f, 15f, 2.5f); poly(7f, 9.5f, 10f, 12f, 7f, 14.5f); lineTo(12.5f, 15f, 17f, 15f) }
        "grid" -> { round(4f, 4f, 7f, 7f, 2f); round(13f, 4f, 7f, 7f, 2f); round(4f, 13f, 7f, 7f, 2f); round(13f, 13f, 7f, 7f, 2f) }
        "info" -> { circle(12f, 12f, 9f); lineTo(12f, 11f, 12f, 16.5f); lineTo(12f, 7.8f, 12.1f, 7.8f) }
        "star" -> {
            val path = Path(); path.moveTo(12f * s, 3.8f * s)
            path.lineTo(14.5f * s, 8.9f * s); path.lineTo(20.1f * s, 9.7f * s); path.lineTo(16.1f * s, 13.6f * s)
            path.lineTo(17f * s, 19.2f * s); path.lineTo(12f * s, 16.6f * s); path.lineTo(7f * s, 19.2f * s)
            path.lineTo(7.9f * s, 13.6f * s); path.lineTo(3.9f * s, 9.7f * s); path.lineTo(9.5f * s, 8.9f * s); path.close()
            drawPath(path, tint, style = line)
        }
        "shield" -> {
            val path = Path(); path.moveTo(12f * s, 3f * s); path.lineTo(19.5f * s, 6f * s); path.lineTo(19.5f * s, 11.5f * s)
            path.cubicTo(19.5f * s, 16.1f * s, 16.3f * s, 19.8f * s, 12f * s, 21f * s)
            path.cubicTo(7.7f * s, 19.8f * s, 4.5f * s, 16.1f * s, 4.5f * s, 11.5f * s); path.lineTo(4.5f * s, 6f * s); path.close()
            drawPath(path, tint, style = line); poly(9f, 12f, 11f, 14f, 15f, 10f)
        }
        "copy" -> { round(8.5f, 8.5f, 12f, 12f, 2.5f); poly(15.5f, 8.5f, 15.5f, 6f, 13f, 3.5f, 6f, 3.5f, 3.5f, 6f, 3.5f, 13f, 6f, 15.5f, 8.5f, 15.5f) }
        "globe" -> {
            circle(12f, 12f, 9f); lineTo(3f, 12f, 21f, 12f)
            val path = Path(); path.moveTo(12f * s, 3f * s)
            path.cubicTo(14.5f * s, 5.6f * s, 15.7f * s, 8.6f * s, 15.7f * s, 12f * s)
            path.cubicTo(15.7f * s, 15.4f * s, 14.5f * s, 18.4f * s, 12f * s, 21f * s)
            path.cubicTo(9.5f * s, 18.4f * s, 8.3f * s, 15.4f * s, 8.3f * s, 12f * s)
            path.cubicTo(8.3f * s, 8.6f * s, 9.5f * s, 5.6f * s, 12f * s, 3f * s)
            drawPath(path, tint, style = line)
        }
        "key" -> { circle(8f, 15f, 4f); poly(11f, 12f, 19.5f, 3.5f); poly(16.5f, 6.5f, 19f, 9f); poly(14f, 9f, 16f, 11f) }
        "paste" -> { round(5f, 4.5f, 14f, 16f, 2.5f); poly(9f, 4.5f, 9f, 3.8f, 10.3f, 2.5f, 13.7f, 2.5f, 15f, 3.8f, 15f, 4.5f); lineTo(9f, 11f, 15f, 11f); lineTo(9f, 15f, 13f, 15f) }
        "bolt" -> {
            val path = Path(); path.moveTo(13f * s, 2.5f * s); path.lineTo(5f * s, 13.5f * s); path.lineTo(11f * s, 13.5f * s)
            path.lineTo(10f * s, 21.5f * s); path.lineTo(18f * s, 10.5f * s); path.lineTo(12f * s, 10.5f * s); path.close()
            drawPath(path, tint)
        }
        "trash" -> { lineTo(4.5f, 7f, 19.5f, 7f); poly(9.5f, 7f, 9.5f, 4.5f, 14.5f, 4.5f, 14.5f, 7f); poly(6.5f, 7f, 7.5f, 20f, 16.5f, 20f, 17.5f, 7f) }
        "file" -> { poly(12f, 3.5f, 12f, 14.5f); poly(7.5f, 10f, 12f, 14.5f, 16.5f, 10f); poly(4.5f, 15.5f, 4.5f, 18.5f, 6.5f, 20.5f, 17.5f, 20.5f, 19.5f, 18.5f, 19.5f, 15.5f) }
        "mail" -> { round(3f, 5f, 18f, 14f, 2.5f); poly(3.5f, 7f, 12f, 13f, 20.5f, 7f) }
        "help" -> { circle(12f, 12f, 9f); poly(9.6f, 9.5f, 11f, 8f, 13f, 8f, 14f, 9.5f, 13.4f, 11f, 12f, 11.4f, 12f, 13f); lineTo(12f, 17f, 12.1f, 17f) }
        "hand" -> {
            poly(9f, 11f, 9f, 5.5f); poly(9f, 11f, 12f, 10f, 12f, 4f); poly(12f, 10f, 15f, 10.5f, 15f, 6f)
            val path = Path(); path.moveTo(15f * s, 10.5f * s); path.lineTo(18f * s, 10.5f * s)
            path.cubicTo(18f * s, 14f * s, 18f * s, 18f * s, 14f * s, 20.5f * s)
            path.cubicTo(10f * s, 22.5f * s, 6f * s, 20f * s, 4.5f * s, 16.5f * s)
            path.lineTo(3.5f * s, 15f * s); path.cubicTo(3f * s, 14f * s, 4.5f * s, 13f * s, 5.3f * s, 13.8f * s)
            path.lineTo(9f * s, 17f * s)
            drawPath(path, tint, style = line)
        }
        "code" -> { poly(8.5f, 7f, 3.5f, 12f, 8.5f, 17f); poly(15.5f, 7f, 20.5f, 12f, 15.5f, 17f); poly(13.5f, 4.5f, 10.5f, 19.5f) }
        "gear" -> {
            circle(12f, 12f, 3f)
            for (i in 0 until 8) {
                val a = i * PI.toFloat() / 4f
                val x1 = 12f + cos(a) * 6.5f
                val y1 = 12f + sin(a) * 6.5f
                val x2 = 12f + cos(a) * 9f
                val y2 = 12f + sin(a) * 9f
                lineTo(x1, y1, x2, y2)
            }
            circle(12f, 12f, 6.5f)
        }
        "win" -> {
            drawRect(tint, p(3f, 5.6f), Size(7.5f * s, 7.5f * s))
            drawRect(tint, p(11.5f, 4.4f), Size(9.5f * s, 8.6f * s))
            drawRect(tint, p(3f, 12.5f), Size(7.5f * s, 7.5f * s))
            drawRect(tint, p(11.5f, 12.5f), Size(9.5f * s, 8.5f * s))
        }
        "lock" -> { round(5f, 10.5f, 14f, 10f, 2.5f); poly(8f, 10.5f, 8f, 8f, 12f, 4f, 16f, 8f, 16f, 10.5f) }
        "route" -> { circle(6f, 18f, 2.5f); circle(18f, 6f, 2.5f); poly(8.5f, 18f, 15f, 18f, 18f, 15f, 18f, 9f, 15f, 6f, 9f, 6f) }
        "keyboard" -> { round(2.5f, 6f, 19f, 12f, 2.5f); lineTo(6f, 9.5f, 6.1f, 9.5f); lineTo(9.3f, 9.5f, 9.4f, 9.5f); lineTo(12.6f, 9.5f, 12.7f, 9.5f); lineTo(15.9f, 9.5f, 16f, 9.5f); lineTo(18f, 9.5f, 18.1f, 9.5f); lineTo(8f, 15.2f, 16f, 15.2f) }
        "rotate" -> { drawArc(tint, 200f, 250f, false, p(4.5f, 4.5f), Size(15f * s, 15f * s), style = line); poly(19.5f, 4.5f, 19.5f, 9f, 15f, 9f) }
        "monitor" -> { round(3f, 4.5f, 18f, 12.5f, 2.2f); lineTo(8.5f, 20f, 15.5f, 20f); lineTo(12f, 17f, 12f, 20f) }
        "mouse" -> { round(6.5f, 3f, 11f, 18f, 5.5f); lineTo(12f, 3f, 12f, 9.5f); lineTo(6.5f, 9.5f, 17.5f, 9.5f) }
        "bell" -> { poly(6f, 16.5f, 6f, 11f, 9f, 5f, 15f, 5f, 18f, 11f, 18f, 16.5f, 19.5f, 18.5f, 4.5f, 18.5f, 6f, 16.5f); lineTo(10f, 20.5f, 14f, 20.5f) }
        "screens" -> { round(2.5f, 5f, 13f, 10f, 1.8f); round(16.5f, 9f, 5f, 10f, 1.4f); lineTo(6f, 18.5f, 12f, 18.5f) }
        "sliders" -> { round(3.5f, 4.5f, 17f, 6f, 3f); round(3.5f, 13.5f, 17f, 6f, 3f); circle(8f, 7.5f, 1.4f, true); circle(16f, 16.5f, 1.4f, true) }
        "image" -> { round(3.5f, 4.5f, 17f, 15f, 2.5f); circle(9f, 9.5f, 1.6f); poly(20.5f, 15.5f, 15.5f, 10.5f, 6.5f, 19.5f) }
        "window" -> { round(3.5f, 4.5f, 17f, 15f, 2.5f); lineTo(3.5f, 9f, 20.5f, 9f) }
        "volume" -> { poly(4.5f, 9.5f, 7.5f, 9.5f, 12f, 5.5f, 12f, 18.5f, 7.5f, 14.5f, 4.5f, 14.5f, 4.5f, 9.5f); drawArc(tint, -45f, 90f, false, p(10.5f, 7.5f), Size(8f * s, 9f * s), style = line) }
        "cube" -> { poly(12f, 3f, 20f, 7.5f, 20f, 16.5f, 12f, 21f, 4f, 16.5f, 4f, 7.5f, 12f, 3f); poly(4f, 7.5f, 12f, 12f, 20f, 7.5f); lineTo(12f, 12f, 12f, 21f) }
        "expand" -> { poly(4f, 9f, 4f, 4f, 9f, 4f); poly(20f, 9f, 20f, 4f, 15f, 4f); poly(4f, 15f, 4f, 20f, 9f, 20f); poly(20f, 15f, 20f, 20f, 15f, 20f) }
        "exit" -> { poly(10f, 4.5f, 6.5f, 4.5f, 4.5f, 6.5f, 4.5f, 17.5f, 6.5f, 19.5f, 10f, 19.5f); poly(14f, 16.5f, 18.5f, 12f, 14f, 7.5f); lineTo(18.5f, 12f, 9f, 12f) }
        "share" -> { circle(17.5f, 5.5f, 2.5f); circle(6.5f, 12f, 2.5f); circle(17.5f, 18.5f, 2.5f); poly(8.7f, 10.8f, 15.3f, 6.8f); poly(8.7f, 13.2f, 15.3f, 17.2f) }
        "backspace" -> { poly(9f, 5.5f, 19.5f, 5.5f, 21f, 7f, 21f, 17f, 19.5f, 18.5f, 9f, 18.5f, 3f, 12f, 9f, 5.5f); poly(12f, 9.5f, 17f, 14.5f); poly(17f, 9.5f, 12f, 14.5f) }
        "chart" -> { round(3.5f, 4.5f, 17f, 15f, 2.5f); poly(7f, 15f, 10f, 11f, 13f, 13.5f, 17f, 8f) }
        "hide" -> { poly(4f, 8f, 4f, 5.5f, 5.5f, 4f, 8f, 4f); poly(16f, 4f, 18.5f, 4f, 20f, 5.5f, 20f, 8f); poly(20f, 16f, 20f, 18.5f, 18.5f, 20f, 16f, 20f); poly(8f, 20f, 5.5f, 20f, 4f, 18.5f, 4f, 16f); lineTo(9f, 12f, 15f, 12f) }
    }
}

@Composable
fun AndroidMark(size: Dp, tint: Color, eyeColor: Color) {
    Canvas(Modifier.size(size)) {
        val s = this.size.minDimension / 24f
        fun p(x: Float, y: Float) = Offset(x * s, y * s)
        drawLine(tint, p(8f, 3.2f), p(6.2f, 1.2f), 1.4f * s, StrokeCap.Round)
        drawLine(tint, p(16f, 3.2f), p(17.8f, 1.2f), 1.4f * s, StrokeCap.Round)
        drawArc(tint, 180f, 180f, true, p(4f, 3f), Size(16f * s, 13f * s))
        drawRect(tint, p(4f, 8.4f), Size(16f * s, 10.2f * s))
        drawRoundRect(tint, p(2f, 7f), Size(1.9f * s, 7.5f * s), CornerRadius(1f * s))
        drawRoundRect(tint, p(20.1f, 7f), Size(1.9f * s, 7.5f * s), CornerRadius(1f * s))
        drawRoundRect(tint, p(8f, 18.4f), Size(2.2f * s, 4.4f * s), CornerRadius(1.1f * s))
        drawRoundRect(tint, p(13.8f, 18.4f), Size(2.2f * s, 4.4f * s), CornerRadius(1.1f * s))
        drawCircle(eyeColor, 1.25f * s, p(8.7f, 6.1f))
        drawCircle(eyeColor, 1.25f * s, p(15.3f, 6.1f))
        drawLine(eyeColor, p(7.8f, 10.2f), p(16.2f, 10.2f), 0.8f * s)
    }
}

@Composable
fun SourceSquare(kind: SourceKind, size: Dp = 30.dp, active: Boolean = true, icon: String? = null) {
    val c = OreachTheme.colors
    val color = if (!active) c.off else sourceColor(kind, c)
    Box(
        Modifier.size(size).clip(RoundedCornerShape(if (size < 26.dp) 7.dp else 9.dp)).background(color),
        contentAlignment = Alignment.Center,
    ) {
        PhoneIcon(icon ?: kind.icon, if (size < 26.dp) 14.dp else 18.dp, Color.White, 2f)
    }
}

fun sourceColor(kind: SourceKind, colors: OreachColors): Color = when (kind) {
    SourceKind.Official -> colors.srcOfficial
    SourceKind.Server -> colors.srcServer
    SourceKind.Tailscale -> colors.srcTs
    SourceKind.None -> colors.off
}

fun levelColor(level: String, colors: OreachColors): Color = when (level) {
    "good" -> colors.good
    "fair" -> colors.fair
    "poor" -> colors.poor
    else -> colors.off
}

@Composable
fun PhoneTag(text: String, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier.height(20.dp).clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.15f)).padding(horizontal = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        PText(text, PhoneType.micro, color, maxLines = 1)
    }
}

@Composable
fun SignalBars(level: String, color: Color, height: Dp = 14.dp) {
    val active = when (level) {
        "good" -> 3
        "fair" -> 2
        "poor" -> 1
        else -> 0
    }
    Canvas(Modifier.height(height).width(16.dp)) {
        val barWidth = 3.5f * (size.height / 14f)
        val heights = listOf(6f, 10f, 14f)
        heights.forEachIndexed { index, h ->
            val alpha = if (index < active) 1f else 0.25f
            drawRoundRect(
                color = color.copy(alpha = color.alpha * alpha),
                topLeft = Offset(index * 6.2f * (size.height / 14f), size.height - h * (size.height / 14f)),
                size = Size(barWidth, h * (size.height / 14f)),
                cornerRadius = CornerRadius(2f * (size.height / 14f)),
            )
        }
    }
}

@Composable
fun PhoneLatency(ms: Int?, level: String, offline: Boolean, measuring: Boolean) {
    val c = OreachTheme.colors
    val color = if (offline) c.off else levelColor(level, c)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SignalBars(level, color)
        PText(
            text = when {
                offline -> "超时"
                measuring -> "测速中"
                else -> "${ms ?: "--"} ms"
            },
            style = PhoneType.labelMedium,
            color = color,
            maxLines = 1,
        )
    }
}

/* ------------------------------------------------------------------ */
/* 按压反馈与按钮                                                       */
/* ------------------------------------------------------------------ */

@Composable
fun Pressable(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    scale: Float = 0.965f,
    onClick: () -> Unit,
    content: @Composable BoxScope.(Boolean) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val current by animateFloatAsState(
        targetValue = if (pressed && enabled) scale else 1f,
        animationSpec = tween(if (pressed) 120 else 260, easing = OreachMotion.sink),
        label = "phone-press",
    )
    Box(
        modifier = modifier
            .graphicsLayer { scaleX = current; scaleY = current }
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick),
    ) {
        content(pressed)
    }
}

@Composable
fun PhoneButton(
    text: String,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    enabled: Boolean = true,
    leadingIcon: String? = null,
    background: Color? = null,
    textColor: Color? = null,
    onClick: () -> Unit,
) {
    val c = OreachTheme.colors
    val bg = when {
        background != null -> background
        primary && !enabled -> c.primaryDisabled
        primary -> c.primary
        else -> c.surface3
    }
    val fg = textColor ?: when {
        primary && !enabled -> Color.White.copy(alpha = 0.72f)
        primary -> c.onPrimary
        else -> c.onSurface
    }
    Pressable(modifier = modifier.height(50.dp), enabled = enabled, scale = 0.96f, onClick = onClick) {
        Row(
            Modifier.fillMaxSize().clip(buttonShape()).background(bg),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leadingIcon != null) {
                PhoneIcon(leadingIcon, 18.dp, fg, 1.8f)
                Spacer(Modifier.width(6.dp))
            }
            PText(text, PhoneType.button, fg, maxLines = 1)
        }
    }
}

@Composable
fun PhoneMiniButton(text: String, onClick: () -> Unit) {
    val c = OreachTheme.colors
    Pressable(Modifier.height(30.dp).clip(RoundedCornerShape(15.dp)).background(c.primaryWeak), onClick = onClick) {
        Box(Modifier.padding(horizontal = 13.dp).fillMaxSize(), contentAlignment = Alignment.Center) {
            PText(text, PhoneType.buttonSmall, c.primary, maxLines = 1)
        }
    }
}

@Composable
fun PhoneIconButton(icon: String, size: Dp = 34.dp, iconSize: Dp = 20.dp, tint: Color? = null, onClick: () -> Unit) {
    val c = OreachTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        Modifier.size(size).clip(CircleShape).background(if (pressed) c.surfacePressed else Color.Transparent)
            .clickable(interaction, null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        PhoneIcon(icon, iconSize, tint ?: c.onSurface2, 1.8f)
    }
}

@Composable
fun PhoneSwitch(on: Boolean, onToggle: () -> Unit, enabled: Boolean = true) {
    val c = OreachTheme.colors
    val offset by animateFloatAsState(if (on) 20f else 0f, tween(240, easing = OreachMotion.sink), label = "switch")
    Box(Modifier.size(50.dp, 30.dp).clip(RoundedCornerShape(15.dp))
        .background(if (on) c.primary else c.surface3)
        .clickable(enabled = enabled, indication = null, interactionSource = remember { MutableInteractionSource() }) { onToggle() }
        .padding(4.dp),
    ) {
        Box(
            Modifier.graphicsLayer { translationX = offset * density }.size(22.dp).shadow(1.dp, CircleShape).clip(CircleShape).background(Color.White),
        )
    }
}

/* ------------------------------------------------------------------ */
/* 卡片、行、标题                                                       */
/* ------------------------------------------------------------------ */

@Composable
fun PhoneCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(cardShape()).background(OreachTheme.colors.surface), content = content)
}

@Composable
fun RowDivider(insetStart: Dp = 62.dp) {
    Box(Modifier.fillMaxWidth().padding(start = insetStart).height(1.dp).background(OreachTheme.colors.divider))
}

@Composable
fun PhoneRow(
    title: String,
    modifier: Modifier = Modifier,
    sub: String? = null,
    icon: String? = null,
    iconTint: Color? = null,
    iconContent: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    end: @Composable RowScope.() -> Unit = {},
) {
    val c = OreachTheme.colors
    val inner: @Composable (Boolean) -> Unit = { pressed ->
        Row(
            modifier.fillMaxWidth().heightIn(min = 66.dp)
                .background(if (pressed) c.surfacePressed else Color.Transparent)
                .padding(start = 18.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when {
                iconContent != null -> iconContent()
                icon != null -> Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                    PhoneIcon(icon, 24.dp, iconTint ?: c.onSurface, 1.8f)
                }
            }
            Column(Modifier.weight(1f)) {
                PText(title, PhoneType.rowTitle, if (enabled) c.onSurface else c.onSurface3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (sub != null) {
                    Spacer(Modifier.height(3.dp))
                    PText(sub, PhoneType.small, c.onSurface2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            end()
        }
    }
    if (onClick != null) {
        Pressable(modifier.fillMaxWidth(), enabled = enabled, scale = 1f, onClick = onClick) { pressed -> inner(pressed) }
    } else {
        inner(false)
    }
}

@Composable
fun LargeTitle(title: String, modifier: Modifier = Modifier, end: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 14.dp, bottom = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        PText(title, PhoneType.largeTitle, maxLines = 1)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), content = end)
    }
}

@Composable
fun PillButton(text: String, icon: String? = null, onClick: () -> Unit) {
    val c = OreachTheme.colors
    Pressable(Modifier.height(40.dp).clip(RoundedCornerShape(20.dp)).background(c.surface), scale = 0.93f, onClick = onClick) {
        Row(Modifier.padding(horizontal = 16.dp).fillMaxSize(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (icon != null) PhoneIcon(icon, 20.dp, c.onSurface, 1.7f)
            PText(text, PhoneType.body, c.onSurface, maxLines = 1)
        }
    }
}

@Composable
fun SmallTitle(text: String, modifier: Modifier = Modifier, end: @Composable RowScope.() -> Unit = {}) {
    val c = OreachTheme.colors
    Row(
        modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 20.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        PText(text, PhoneType.small.copy(fontWeight = FontWeight.Medium), c.onSurface2)
        end()
    }
}

@Composable
fun Footnote(text: String, modifier: Modifier = Modifier, center: Boolean = false) {
    PText(
        text,
        PhoneType.caption,
        OreachTheme.colors.onSurface2,
        modifier = modifier.padding(horizontal = 10.dp, vertical = 12.dp),
        textAlign = if (center) TextAlign.Center else TextAlign.Start,
    )
}

/* ------------------------------------------------------------------ */
/* 输入框                                                              */
/* ------------------------------------------------------------------ */

@Composable
fun PhoneTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    mono: Boolean = false,
    numeric: Boolean = false,
    password: Boolean = false,
    maxLength: Int = Int.MAX_VALUE,
    background: Color? = null,
) {
    val c = OreachTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(14.dp)
    BasicTextField(
        value = value,
        onValueChange = { if (it.length <= maxLength) onValueChange(it) },
        modifier = modifier.fillMaxWidth().height(50.dp),
        singleLine = true,
        textStyle = (if (mono) PhoneType.mono else PhoneType.body).copy(color = c.onSurface),
        cursorBrush = SolidColor(c.primary),
        interactionSource = interaction,
        keyboardOptions = KeyboardOptions(
            keyboardType = when {
                numeric -> KeyboardType.Number
                password -> KeyboardType.Password
                else -> KeyboardType.Text
            },
        ),
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        decorationBox = { inner ->
            Box(
                Modifier.fillMaxSize().clip(shape)
                    .background(background ?: c.surface3)
                    .border(1.5.dp, if (focused) c.primary else Color.Transparent, shape)
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) PText(placeholder, PhoneType.body, c.onSurface3, maxLines = 1)
                inner()
            }
        },
    )
}

@Composable
fun FieldBlock(label: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 14.dp)) {
        PText(label, PhoneType.label, OreachTheme.colors.onSurface2)
        Spacer(Modifier.height(8.dp))
        content()
    }
}

/* ------------------------------------------------------------------ */
/* 弹窗外壳与弹窗内的通用件                                             */
/* ------------------------------------------------------------------ */

@Composable
fun PhoneDialog(wide: Boolean = false, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val c = OreachTheme.colors
    Box(
        Modifier.fillMaxSize().background(c.scrim)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier.fillMaxWidth().widthIn(max = if (wide) 460.dp else 420.dp)
                .heightIn(max = 660.dp)
                .shadow(30.dp, dialogShape())
                .clip(dialogShape()).background(c.dialog)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .padding(top = 24.dp, bottom = 20.dp),
            content = content,
        )
    }
}

@Composable
fun DialogTitle(text: String) {
    PText(text, PhoneType.dialogTitle, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp).padding(top = 0.dp), textAlign = TextAlign.Center)
}

@Composable
fun DialogDesc(text: String, modifier: Modifier = Modifier) {
    PText(
        text, PhoneType.small, OreachTheme.colors.onSurface2,
        modifier = modifier.fillMaxWidth().padding(start = 28.dp, end = 28.dp, top = 4.dp, bottom = 16.dp),
        textAlign = TextAlign.Center,
    )
}

@Composable
fun DialogSection(text: String) {
    PText(text, PhoneType.caption.copy(fontWeight = FontWeight.Medium), OreachTheme.colors.onSurface2,
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 6.dp))
}

@Composable
fun DialogRow(key: String, value: String, modifier: Modifier = Modifier, mono: Boolean = false, end: (@Composable RowScope.() -> Unit)? = null) {
    val c = OreachTheme.colors
    Row(
        modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PText(key, PhoneType.label, c.onSurface2, Modifier.width(72.dp))
        if (mono) {
            PText(value, PhoneType.mono, modifier = Modifier.weight(1f))
        } else {
            PText(value, PhoneType.body, modifier = Modifier.weight(1f))
        }
        if (end != null) end()
    }
}

@Composable
fun ColumnScope.DialogBody(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()), content = content)
}

@Composable
fun DialogButtons(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
fun DialogLink(text: String, color: Color? = null, onClick: () -> Unit) {
    Pressable(Modifier, onClick = onClick) {
        Box(Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) {
            PText(text, PhoneType.body, color ?: OreachTheme.colors.primary)
        }
    }
}

@Composable
fun DialogSteps(current: Int) {
    Row(Modifier.fillMaxWidth().padding(bottom = 14.dp), horizontalArrangement = Arrangement.Center) {
        repeat(3) { index ->
            val active = index + 1 == current
            val width by animateFloatAsState(if (active) 30f else 18f, tween(180), label = "step")
            Box(
                Modifier.width(width.dp).height(4.dp).clip(RoundedCornerShape(2.dp))
                    .background(if (active) OreachTheme.colors.primary else OreachTheme.colors.surface3),
            )
            if (index < 2) Spacer(Modifier.width(6.dp))
        }
    }
}

@Composable
fun FingerprintBox(groups: List<String>) {
    val rows = groups.chunked(4)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 10.dp)
            .clip(RoundedCornerShape(16.dp)).background(OreachTheme.colors.surface3)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.Center) {
                row.forEach { group ->
                    PText(group, PhoneType.monoLarge, modifier = Modifier.padding(horizontal = 7.dp), maxLines = 1)
                }
            }
        }
    }
}

@Composable
fun NoticeBox(text: String, warn: Boolean = false, modifier: Modifier = Modifier) {
    val c = OreachTheme.colors
    Box(
        modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(if (warn) c.poor.copy(alpha = 0.12f) else c.surface3)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        PText(text, PhoneType.caption, if (warn) c.poor else c.onSurface2)
    }
}

@Composable
fun Spinner(color: Color, size: Dp = 22.dp) {
    val transition = rememberInfiniteTransition(label = "spin")
    val angle by transition.animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "angle")
    Canvas(Modifier.size(size)) {
        rotate(angle) {
            drawArc(color, 0f, 280f, false, style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round))
        }
    }
}

@Composable
fun WaitingBox(text: String, color: Color? = null, sub: String? = null) {
    val c = OreachTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 6.dp)
            .clip(RoundedCornerShape(18.dp)).background(c.surface3)
            .padding(horizontal = 16.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spinner(color ?: c.primary)
        Column(Modifier.weight(1f)) {
            PText(text, PhoneType.bodyTight, c.onSurface)
            if (sub != null) {
                Spacer(Modifier.height(2.dp))
                PText(sub, PhoneType.caption, c.onSurface2)
            }
        }
    }
}

/* ------------------------------------------------------------------ */
/* 线路卡背景、缩略图、头像                                             */
/* ------------------------------------------------------------------ */

@Composable
fun ConstructivistBackground(kind: SourceKind, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "route-bg")
    val phase by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(12000, easing = LinearEasing), RepeatMode.Reverse), label = "pan")
    val colors = when (kind) {
        SourceKind.Official -> listOf(Color(0xFF0B1236), Color(0xFF2A4BFF), Color(0xFF5A37D8), Color(0xFFA0338C))
        SourceKind.Server -> listOf(Color(0xFF052520), Color(0xFF12B981), Color(0xFF1A6FD6), Color(0xFF0FA3A0))
        SourceKind.Tailscale -> listOf(Color(0xFF140C36), Color(0xFF7C4DFF), Color(0xFF4A5BF0), Color(0xFFD0408F))
        else -> listOf(Color(0xFF15171D), Color(0xFF3C4252), Color(0xFF2D3343), Color(0xFF4B5163))
    }
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRect(
            Brush.linearGradient(
                colors = listOf(colors[0], lerp(colors[0], colors[2], 0.38f), colors[0]),
                start = Offset(0f, 0f), end = Offset(w, h),
            ),
        )
        drawCircle(colors[1].copy(alpha = 0.55f), radius = w * 0.42f, center = Offset(w * (0.78f + phase * 0.02f), h * (0.18f - phase * 0.03f)))
        drawCircle(colors[2].copy(alpha = 0.38f), radius = w * 0.30f, center = Offset(w * (0.18f - phase * 0.02f), h * (0.76f + phase * 0.03f)))
        rotate(-24f + phase * 3f, pivot = Offset(w * 0.5f, h * 0.5f)) {
            drawRoundRect(colors[3].copy(alpha = 0.30f), Offset(w * 0.42f, -h * 0.2f), Size(w * 0.22f, h * 1.4f), CornerRadius(8f))
            drawRoundRect(colors[1].copy(alpha = 0.22f), Offset(w * 0.02f, h * 0.56f), Size(w * 0.14f, h * 0.9f), CornerRadius(8f))
        }
        rotate(18f, pivot = Offset(w * 0.2f, h * 0.3f)) {
            drawCircle(colors[3].copy(alpha = 0.24f), radius = w * 0.13f, center = Offset(w * 0.2f, h * 0.3f), style = Stroke(width = w * 0.012f))
        }
        drawCircle(Color.White.copy(alpha = 0.10f), radius = w * 0.06f, center = Offset(w * (0.62f + phase * 0.05f), h * 0.36f))
        drawLine(Color.White.copy(alpha = 0.12f), Offset(w * 0.05f, h * 0.9f), Offset(w * 0.62f, h * 0.62f), strokeWidth = 1.5f)
    }
}

@Composable
fun Sparkline(values: List<Int>, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        if (values.size < 2) return@Canvas
        val max = (values.maxOrNull() ?: 1) * 1.12f
        val min = (values.minOrNull() ?: 0) * 0.88f
        val span = (max - min).takeIf { it > 0.1f } ?: 1f
        val path = Path()
        values.forEachIndexed { index, value ->
            val x = index.toFloat() / (values.size - 1) * size.width
            val y = size.height - 6f - ((value - min) / span) * (size.height - 20f)
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val fill = Path().apply {
            addPath(path)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }
        drawPath(fill, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.42f), Color.Transparent)))
        drawPath(path, Color.White, style = Stroke(width = 1.6f))
    }
}

@Composable
fun DesktopThumb(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRect(
            Brush.radialGradient(
                colors = listOf(Color(0xFFFF9A4D), Color(0xFFC2386A), Color(0xFF2A1240)),
                center = Offset(w * 0.72f, h * 0.28f),
                radius = w * 1.1f,
            ),
        )
        drawRoundRect(Color(0xFFF5F6FA).copy(alpha = 0.94f), Offset(w * 0.10f, h * 0.14f), Size(w * 0.48f, h * 0.50f), CornerRadius(3f))
        drawRect(Color(0xFF3482FF), Offset(w * 0.10f, h * 0.14f), Size(w * 0.48f, h * 0.08f))
        drawRoundRect(Color(0xFF1C1C20).copy(alpha = 0.94f), Offset(w * 0.46f, h * 0.32f), Size(w * 0.42f, h * 0.40f), CornerRadius(3f))
        drawRect(Color(0xFF5EF29B), Offset(w * 0.50f, h * 0.40f), Size(w * 0.24f, h * 0.03f))
        drawRect(Color.White.copy(alpha = 0.5f), Offset(w * 0.50f, h * 0.47f), Size(w * 0.30f, h * 0.02f))
        drawRect(Color.White.copy(alpha = 0.35f), Offset(w * 0.50f, h * 0.53f), Size(w * 0.26f, h * 0.02f))
        drawRect(Color(0xCC101018), Offset(0f, h * 0.87f), Size(w, h * 0.13f))
        repeat(4) { index ->
            drawRoundRect(Color.White.copy(alpha = 0.75f), Offset(w * (0.38f + index * 0.07f), h * 0.925f), Size(6f, 6f), CornerRadius(2f))
        }
    }
}

@Composable
fun LandscapeThumb(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRect(Brush.linearGradient(listOf(Color(0xFF0B1236), Color(0xFF1B3E9E), Color(0xFFA0338C)), Offset(0f, 0f), Offset(w, h)))
        drawCircle(Color(0xFF5A37D8).copy(alpha = 0.6f), w * 0.34f, Offset(w * 0.75f, h * 0.3f))
        drawCircle(Color(0xFFFF9A4D).copy(alpha = 0.35f), w * 0.16f, Offset(w * 0.25f, h * 0.72f))
        drawRoundRect(Color.White.copy(alpha = 0.10f), Offset(w * 0.1f, h * 0.2f), Size(w * 0.55f, h * 0.55f), CornerRadius(6f))
        drawLine(Color.White.copy(alpha = 0.2f), Offset(w * 0.1f, h * 0.8f), Offset(w * 0.9f, h * 0.55f), 2f)
    }
}

@Composable
fun PortraitThumb(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRect(Brush.linearGradient(listOf(Color(0xFF0B1236), Color(0xFF1C2E7A), Color(0xFF5A37D8)), Offset(0f, 0f), Offset(w, h)))
        drawCircle(Color(0xFFA0338C).copy(alpha = 0.55f), w * 0.7f, Offset(w * 0.8f, h * 0.25f))
        drawCircle(Color(0xFF3482FF).copy(alpha = 0.35f), w * 0.4f, Offset(w * 0.2f, h * 0.78f))
        drawRoundRect(Color.White.copy(alpha = 0.10f), Offset(w * 0.22f, h * 0.18f), Size(w * 0.56f, h * 0.5f), CornerRadius(w * 0.05f))
        drawRoundRect(Color.White.copy(alpha = 0.24f), Offset(w * 0.22f, h * 0.18f), Size(w * 0.56f, h * 0.5f), CornerRadius(w * 0.05f), style = Stroke(width = 2f))
        drawCircle(Color(0xFFFF9A4D).copy(alpha = 0.5f), w * 0.14f, Offset(w * 0.2f, h * 0.2f))
    }
}

@Composable
fun DeviceThumb(device: PhoneDevice, modifier: Modifier = Modifier) {
    Box(modifier.clip(RoundedCornerShape(0.dp))) {
        when {
            device.shot -> DesktopThumb(Modifier.fillMaxSize())
            device.os == DeviceOs.Windows -> LandscapeThumb(Modifier.fillMaxSize())
            else -> PortraitThumb(Modifier.fillMaxSize())
        }
    }
}

@Composable
fun CatAvatar(size: Dp, ringColor: Color?) {
    val c = OreachTheme.colors
    Box(
        Modifier.size(size).clip(CircleShape)
            .then(if (ringColor != null) Modifier.border(2.5.dp, ringColor, CircleShape) else Modifier)
            .background(if (ringColor == null) c.surface3 else Color.Transparent),
        contentAlignment = Alignment.Center,
    ) {
        if (ringColor == null) {
            PhoneIcon("me", size * 0.45f, c.onSurface2, 1.6f)
        } else {
            Canvas(Modifier.fillMaxSize()) {
                drawRect(Brush.linearGradient(listOf(Color(0xFFEEF2FF), Color(0xFFF6ECFF)), Offset(0f, 0f), Offset(size.toPx(), size.toPx())))
                val s = this.size.minDimension / 100f
                fun p(x: Float, y: Float) = Offset(x * s, y * s)
                val white = Color(0xFFFBF9FF)
                val line = Color(0xFF6A5B86)
                val path = Path()
                path.moveTo(30f * s, 34f * s); path.lineTo(26f * s, 14f * s); path.lineTo(43f * s, 24f * s)
                path.lineTo(57f * s, 24f * s); path.lineTo(74f * s, 14f * s); path.lineTo(70f * s, 34f * s)
                path.cubicTo(82f * s, 44f * s, 82f * s, 70f * s, 68f * s, 80f * s)
                path.cubicTo(54f * s, 90f * s, 46f * s, 90f * s, 32f * s, 80f * s)
                path.cubicTo(18f * s, 70f * s, 18f * s, 44f * s, 30f * s, 34f * s)
                path.close()
                drawPath(path, white)
                drawPath(path, line.copy(alpha = 0.25f), style = Stroke(1.2f * s))
                drawCircle(Color(0xFFFFC6D9), 4f * s, p(36f, 48f))
                drawRoundRect(Color(0xFF3D3352), p(33f, 52f), Size(8f * s, 10f * s), CornerRadius(4f * s))
                drawRoundRect(Color(0xFF3D3352), p(59f, 52f), Size(8f * s, 10f * s), CornerRadius(4f * s))
                drawCircle(Color.White, 1.6f * s, p(36f, 55f))
                drawCircle(Color.White, 1.6f * s, p(62f, 55f))
                drawCircle(Color(0xFFFF9FBF), 2.5f * s, p(50f, 67f))
                drawLine(line.copy(alpha = 0.5f), p(50f, 69f), p(50f, 73f), 1.2f * s, StrokeCap.Round)
                drawLine(line.copy(alpha = 0.5f), p(50f, 73f), p(46f, 76f), 1.2f * s, StrokeCap.Round)
                drawLine(line.copy(alpha = 0.5f), p(50f, 73f), p(54f, 76f), 1.2f * s, StrokeCap.Round)
                drawLine(line.copy(alpha = 0.45f), p(18f, 64f), p(32f, 66f), 1.2f * s, StrokeCap.Round)
                drawLine(line.copy(alpha = 0.45f), p(18f, 71f), p(32f, 72f), 1.2f * s, StrokeCap.Round)
                drawLine(line.copy(alpha = 0.45f), p(82f, 64f), p(68f, 66f), 1.2f * s, StrokeCap.Round)
                drawLine(line.copy(alpha = 0.45f), p(82f, 71f), p(68f, 72f), 1.2f * s, StrokeCap.Round)
            }
        }
    }
}

@Composable
fun ChevronRight(size: Dp = 18.dp, tint: Color? = null) {
    PhoneIcon("chev-r", size, tint ?: OreachTheme.colors.onSurface3, 2f)
}
