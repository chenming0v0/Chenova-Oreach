// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.theme

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.resources.Res
import io.github.chenming0v0.oreach.resources.prototype_android_mask
import org.jetbrains.compose.resources.painterResource

internal data class PrototypeGlyphPath(
    val data: String,
    val fill: Boolean,
    val stroke: Boolean,
    val evenOdd: Boolean,
    val scale: Float,
    val tx: Float,
    val ty: Float,
)

/** 供云端逐个构造和渲染；Android 为原型的独立位图遮罩。 */
val prototypeGlyphNames: List<String> = prototypeGlyphPaths.keys.toList()

internal fun prototypeGlyphVector(name: String, strokeWidth: Float): ImageVector {
    val builder = ImageVector.Builder(
        name = "prototype-$name",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    )
    for (part in prototypeGlyphPaths[name].orEmpty()) {
        builder.addGroup(scaleX = part.scale, scaleY = part.scale, translationX = part.tx, translationY = part.ty)
        builder.addPath(
            pathData = PathParser().parsePathString(part.data).toNodes(),
            pathFillType = if (part.evenOdd) PathFillType.EvenOdd else PathFillType.NonZero,
            fill = if (part.fill) SolidColor(Color.Black) else null,
            stroke = if (part.stroke) SolidColor(Color.Black) else null,
            strokeLineWidth = if (part.stroke) strokeWidth else 0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
        builder.clearGroup()
    }
    return builder.build()
}

/** 所有入口共用原型几何；不把 XML 交给 PathParser。 */
@Composable
fun PrototypeGlyph(name: String, size: Dp, tint: Color, strokeWidth: Float = 1.8f, modifier: Modifier = Modifier) {
    if (name == "android") {
        // tokens.css 的遮罩居中，宽度为图标盒子的 80%，保持 PNG 原始比例。
        Box(modifier.size(size), contentAlignment = Alignment.Center) {
            Image(
                painter = painterResource(Res.drawable.prototype_android_mask),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(0.8f),
                contentScale = ContentScale.Fit,
                colorFilter = ColorFilter.tint(tint),
            )
        }
    } else {
        val vector = remember(name, strokeWidth) { prototypeGlyphVector(name, strokeWidth) }
        Image(
            imageVector = vector,
            contentDescription = null,
            modifier = modifier.size(size),
            colorFilter = ColorFilter.tint(tint),
            contentScale = ContentScale.Fit,
        )
    }
}

@Composable
internal fun PrototypeRefreshMark(tint: Color) {
    val angle = if (LocalPrototypeMotion.current.reduced) null else {
        rememberInfiniteTransition(label = "refresh-mark").animateFloat(
            0f, 360f, infiniteRepeatable(tween(1000, easing = LinearEasing)), label = "refresh-angle",
        )
    }
    PrototypeGlyph("refresh", 22.dp, tint, 2f, Modifier.graphicsLayer { rotationZ = angle?.value ?: 0f })
}
