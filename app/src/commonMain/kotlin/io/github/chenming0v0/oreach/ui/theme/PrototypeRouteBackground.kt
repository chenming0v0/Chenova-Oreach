// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.theme

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.resources.Res
import io.github.chenming0v0.oreach.resources.prototype_landscape
import org.jetbrains.compose.resources.imageResource
import kotlin.math.cos
import kotlin.math.sin

/** CSS hue-rotate 后 saturate；无来源时执行 grayscale + brightness。 */
internal fun prototypeRouteMatrix(source: String, glass: Boolean): ColorMatrix {
    if (source == "none") {
        // CSS grayscale(1) 先转换亮度，再 brightness(.7)；后续饱和度不改变灰色。
        return ColorMatrix(floatArrayOf(
            .2126f * .7f, .7152f * .7f, .0722f * .7f, 0f, 0f,
            .2126f * .7f, .7152f * .7f, .0722f * .7f, 0f, 0f,
            .2126f * .7f, .7152f * .7f, .0722f * .7f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        ))
    }
    val angle = when (source) { "official" -> -28.0; "server" -> -120.0; else -> 0.0 } * kotlin.math.PI / 180.0
    val c = cos(angle).toFloat()
    val s = sin(angle).toFloat()
    val hue = floatArrayOf(
        .213f + c * .787f - s * .213f, .715f - c * .715f - s * .715f, .072f - c * .072f + s * .928f,
        .213f - c * .213f + s * .143f, .715f + c * .285f + s * .140f, .072f - c * .072f - s * .283f,
        .213f - c * .213f - s * .787f, .715f - c * .715f + s * .715f, .072f + c * .928f + s * .072f,
    )
    val saturation = (if (source == "server") 1.1f else 1f) * if (glass) 1.7f else 1f
    val weights = floatArrayOf(.213f, .715f, .072f)
    val output = FloatArray(20)
    for (row in 0..2) for (col in 0..2) {
        for (k in 0..2) {
            val sat = weights[k] * (1f - saturation) + if (row == k) saturation else 0f
            output[row * 5 + col] += sat * hue[k * 3 + col]
        }
    }
    output[18] = 1f
    return ColorMatrix(output)
}

/** 图片、滤镜与模糊均在背景节点；文字和点击内容由页面叠放。 */
@Composable
fun PrototypeRouteBackground(
    source: String,
    modifier: Modifier = Modifier,
    animateBackground: Boolean = LocalPrototypeMotion.current.decorations && !LocalPrototypeMotion.current.reduced,
    glassTop: Dp? = 50.dp,
    blurEnabled: Boolean = true,
) {
    val photo = imageResource(Res.drawable.prototype_landscape)
    val texture = remember(photo) { ShaderBrush(ImageShader(photo, TileMode.Clamp, TileMode.Clamp)) }
    val phase = if (animateBackground) {
        val transition = rememberInfiniteTransition(label = "prototype-route-pan")
        val value by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(24_000, easing = OreachMotion.cssEaseInOut), RepeatMode.Reverse), label = "pan")
        value
    } else 0f
    BoxWithConstraints(modifier.clip(RectangleShape)) {
        val width = maxWidth
        val height = maxHeight
        RouteImage(source, width, height, texture, photo.width, photo.height, phase, animateBackground)
        if (glassTop != null && blurEnabled) {
            Box(Modifier.matchParentSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithCache {
                    val inset = 12.dp.toPx()
                    val area = Rect(inset, glassTop.toPx(), size.width - inset, size.height - inset)
                    val outsideGlass = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(Rect(Offset.Zero, size))
                        addRoundRect(RoundRect(area, CornerRadius(20.dp.toPx())))
                    }
                    onDrawWithContent {
                        drawContent()
                        drawPath(outsideGlass, Color.Black, blendMode = BlendMode.Clear)
                    }
                }) {
                RouteImage(source, width, height, texture, photo.width, photo.height, phase, animateBackground, glassTop)
            }
        }
    }
}

@Composable
private fun RouteImage(source: String, width: Dp, height: Dp, texture: Brush, photoWidth: Int, photoHeight: Int,
    phase: Float, animateBackground: Boolean, glassTop: Dp? = null) {
    val glass = glassTop != null
    val filter = remember(source, glass) { ColorFilter.colorMatrix(prototypeRouteMatrix(source, glass)) }
    val radius = 26.dp
    val bleed = if (glass) radius * 3 else 0.dp
    Box(Modifier.requiredSize(width, height), contentAlignment = Alignment.Center) {
        Canvas(Modifier.requiredSize(width + bleed * 2, height + bleed * 2)
            .then(if (glass) Modifier.blur(radius, BlurredEdgeTreatment.Unbounded) else Modifier)) {
            val frame = Size(width.toPx() * 1.2f, height.toPx() * 1.2f)
            val fit = maxOf(frame.width / photoWidth, frame.height / photoHeight)
            val zoom = if (animateBackground) 1.02f + phase * .08f else 1f
            val drift = if (animateBackground) Offset(frame.width * (-.03f + phase * .06f), frame.height * (.02f - phase * .04f))
                else Offset.Zero
            val drawScale = fit * zoom
            val origin = Offset(size.width / 2f, size.height / 2f) + drift + Offset(
                -.5f * photoWidth * drawScale,
                (-frame.height * .5f + (frame.height - photoHeight * fit) * PrototypeCrop.route) * zoom,
            )
            if (glassTop == null) {
                drawRouteTexture(texture, filter, origin, drawScale)
            } else {
                val inset = 12.dp.toPx()
                val left = (size.width - width.toPx()) / 2f
                val top = (size.height - height.toPx()) / 2f
                val area = Rect(left + inset, top + glassTop.toPx(), left + width.toPx() - inset, top + height.toPx() - inset)
                drawMirroredBackdrop(area) { drawRouteTexture(texture, filter, origin, drawScale) }
            }
        }
    }
}

private fun DrawScope.drawRouteTexture(texture: Brush, filter: ColorFilter, origin: Offset, drawScale: Float) {
    withTransform({
        translate(origin.x, origin.y)
        scale(drawScale, drawScale, pivot = Offset.Zero)
    }) {
        drawRect(texture, topLeft = Offset(-origin.x / drawScale, -origin.y / drawScale),
            size = Size(size.width / drawScale, size.height / drawScale), colorFilter = filter)
    }
}

private fun DrawScope.drawMirroredBackdrop(area: Rect, drawBackdrop: DrawScope.() -> Unit) {
    val horizontal = floatArrayOf(0f, area.left, area.right, size.width)
    val vertical = floatArrayOf(0f, area.top, area.bottom, size.height)
    for (column in 0..2) for (row in 0..2) {
        clipRect(horizontal[column], vertical[row], horizontal[column + 1], vertical[row + 1]) {
            scale(
                scaleX = if (column == 1) 1f else -1f,
                scaleY = if (row == 1) 1f else -1f,
                pivot = Offset(horizontal[if (column == 2) 2 else 1], vertical[if (row == 2) 2 else 1]),
                block = drawBackdrop,
            )
        }
    }
}
