// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.theme

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.resources.Res
import io.github.chenming0v0.oreach.resources.prototype_landscape
import org.jetbrains.compose.resources.painterResource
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
    val phase = if (animateBackground) {
        val transition = rememberInfiniteTransition(label = "prototype-route-pan")
        val value by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(24_000, easing = OreachMotion.cssEaseInOut), RepeatMode.Reverse), label = "pan")
        value
    } else 0f
    BoxWithConstraints(modifier.clip(RectangleShape)) {
        val width = maxWidth
        val height = maxHeight
        RouteImage(source, width, height, phase, animateBackground, glass = false)
        if (glassTop != null && blurEnabled) {
            Box(Modifier.matchParentSize().drawWithCache {
                val inset = 12.dp.toPx()
                val area = Rect(inset, glassTop.toPx(), size.width - inset, size.height - inset)
                val mask = Path().apply { addRoundRect(RoundRect(area, CornerRadius(20.dp.toPx()))) }
                onDrawWithContent {
                    clipPath(mask) { this@onDrawWithContent.drawContent() }
                }
            }) {
                RouteImage(source, width, height, phase, animateBackground, glass = true)
            }
        }
    }
}

@Composable
private fun RouteImage(source: String, width: Dp, height: Dp, phase: Float, animateBackground: Boolean, glass: Boolean) {
    val filter = remember(source, glass) { ColorFilter.colorMatrix(prototypeRouteMatrix(source, glass)) }
    Box(Modifier.requiredSize(width, height), contentAlignment = Alignment.Center) {
        Image(
            painter = painterResource(Res.drawable.prototype_landscape),
            contentDescription = null,
            modifier = Modifier.requiredSize(width * 1.2f, height * 1.2f)
                .then(if (glass) Modifier.blur(26.dp, BlurredEdgeTreatment.Rectangle) else Modifier)
                .graphicsLayer {
                    scaleX = if (animateBackground) 1.02f + phase * .08f else 1f
                    scaleY = scaleX
                    translationX = if (animateBackground) size.width * (-.03f + phase * .06f) else 0f
                    translationY = if (animateBackground) size.height * (.02f - phase * .04f) else 0f
                },
            contentScale = ContentScale.Crop,
            alignment = BiasAlignment(0f, PrototypeCrop.route * 2f - 1f),
            colorFilter = filter,
        )
    }
}
