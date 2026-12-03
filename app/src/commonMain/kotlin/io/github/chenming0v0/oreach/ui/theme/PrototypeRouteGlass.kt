// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.theme

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.random.Random

@Composable
internal fun PrototypeRouteGlass(modifier: Modifier = Modifier, empty: Boolean = false, content: @Composable BoxScope.() -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    val motion = LocalPrototypeMotion.current
    val sweep = if (motion.decorations && !motion.reduced) {
        rememberInfiniteTransition(label = "glass-sweep").animateFloat(0f, 1f,
            infiniteRepeatable(tween(7_000, easing = LinearEasing)), label = "sweep-position")
    } else null
    Box(modifier.routeGlassOuterShadow().clip(shape)
        .drawWithCache {
            val midpoint = Offset(size.width / 2f, size.height / 2f)
            val half = (size.width + size.height) / 4f
            val diagonal = Offset(half, half)
            val neutralLight = if (empty) .048f else 0f
            fun white(opacity: Float) = Color.White.copy(alpha = opacity + (1f - opacity) * neutralLight)
            val tint = Brush.linearGradient(0f to white(.20f), .55f to white(.06f), 1f to white(.10f),
                start = midpoint - diagonal, end = midpoint + diagonal)
            val sweepWidth = size.width * .34f
            val clearWhite = Color.White.copy(alpha = 0f)
            val sweepColors = listOf(clearWhite, Color.White.copy(alpha = .16f), clearWhite)
            val staticSweep = Brush.horizontalGradient(sweepColors, endX = sweepWidth)
            val random = Random(460)
            val points = List((size.width * size.height / 1.9.dp.toPx().let { it * it }).toInt().coerceIn(0, 24_000)) {
                Offset(random.nextFloat() * size.width, random.nextFloat() * size.height)
            }
            onDrawBehind {
                drawRect(tint)
                drawPoints(points, PointMode.Points, Color.White.copy(alpha = 0.035f), strokeWidth = .75.dp.toPx())
                drawLine(Brush.horizontalGradient(listOf(Color.Transparent, Color(0x70FFFFFF), Color.Transparent)),
                    start = Offset(18.dp.toPx(), 1.dp.toPx()), end = Offset(size.width - 18.dp.toPx(), 1.dp.toPx()), strokeWidth = 1.dp.toPx())
                val progress = sweep?.value
                if (progress == null) {
                    drawRect(staticSweep, size = Size(sweepWidth, size.height))
                } else if (progress > .72f) {
                    val travel = OreachMotion.inOut.transform((progress - .72f) / .28f)
                    val slope = .32492f
                    val span = sweepWidth / (1f + slope * slope)
                    val start = Offset(sweepWidth * (-1.2f + 3.8f * travel), size.height / 2f)
                    drawRect(Brush.linearGradient(sweepColors, start, start + Offset(span, span * slope)))
                }
            }
        }.border(1.dp, Color(0x3DFFFFFF), shape), content = content)
}

private fun Modifier.routeGlassOuterShadow() = drawWithCache {
    val radius = 20.dp.toPx()
    val inset = 1.5.dp.toPx()
    val drop = 8.dp.toPx()
    val outline = Path().apply { addRoundRect(RoundRect(Rect(Offset.Zero, size), CornerRadius(radius))) }
    onDrawWithContent {
        clipPath(outline, clipOp = ClipOp.Difference) {
            for (ring in 12 downTo 1) {
                val spread = ring * inset
                drawRoundRect(
                    Color.Black.copy(alpha = .026f * (1f - ring / 13f)),
                    topLeft = Offset(-spread, drop - spread),
                    size = Size(size.width + 2 * spread, size.height + 2 * spread),
                    cornerRadius = CornerRadius(radius + spread),
                )
            }
        }
        drawContent()
    }
}

@Composable
internal fun RouteStatusDot(active: Boolean, size: Dp = 12.dp, tint: Color = Color(0xFF5EF29B)) {
    val motion = LocalPrototypeMotion.current
    val pulse = if (active && motion.decorations && !motion.reduced) {
        val transition = rememberInfiniteTransition(label = "route-status")
        val alpha by transition.animateFloat(0.1f, 0.42f, infiniteRepeatable(tween(850), RepeatMode.Reverse), label = "route-status-halo")
        alpha
    } else 0.18f
    val color = if (active) tint else Color(0xFFB8BCC8)
    Box(Modifier.size(size).background(color.copy(alpha = pulse), CircleShape), contentAlignment = Alignment.Center) {
        Box(Modifier.size(size * .6f).background(color, CircleShape))
    }
}

internal fun Modifier.prototypeSlowZoom(): Modifier = composed {
    val motion = LocalPrototypeMotion.current
    if (!motion.decorations || motion.reduced) return@composed this
    val progress = rememberInfiniteTransition(label = "empty-zoom").animateFloat(1f, 1.065f,
        infiniteRepeatable(tween(12_000, easing = OreachMotion.inOut), RepeatMode.Reverse), label = "empty-artwork")
    graphicsLayer { scaleX = progress.value; scaleY = scaleX }
}

@Composable
internal fun PrototypeLatency(value: Int?, content: @Composable (String) -> Unit) {
    if (LocalPrototypeMotion.current.reduced) {
        content(value?.toString() ?: "--")
    } else AnimatedContent(value, transitionSpec = {
        (slideInVertically(tween(230)) { it / 2 } + fadeIn(tween(170))) togetherWith
            (slideOutVertically(tween(190)) { -it / 2 } + fadeOut(tween(170)))
    }, label = "route-latency") { content(it?.toString() ?: "--") }
}
