// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.theme

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.resources.Res
import io.github.chenming0v0.oreach.resources.prototype_avatar
import io.github.chenming0v0.oreach.resources.prototype_landscape
import io.github.chenming0v0.oreach.resources.prototype_portrait
import org.jetbrains.compose.resources.painterResource

/** CSS object-position 的纵向百分比，应用于 object-fit: cover 的溢出部分。 */
object PrototypeCrop {
    const val thumbnail = 0.30f
    const val avatar = 0.30f
    const val empty = 0.36f
    const val phoneDetail = 0.38f
    const val desktopDetail = 0.58f
    const val route = 0.62f
}

@Composable
fun PrototypeArtwork(
    portrait: Boolean,
    modifier: Modifier = Modifier,
    positionY: Float = PrototypeCrop.thumbnail,
    dim: Boolean = false,
) {
    Box(modifier.clip(androidx.compose.ui.graphics.RectangleShape)) {
        Image(
            painter = painterResource(if (portrait) Res.drawable.prototype_portrait else Res.drawable.prototype_landscape),
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
            alignment = BiasAlignment(0f, positionY * 2f - 1f),
        )
        if (dim) Box(Modifier.matchParentSize().background(Color(0x66000000)))
    }
}

internal fun prototypeEmptyGlassMatrix(): ColorMatrix = ColorMatrix().apply { setToSaturation(1.6f) }

/** 按整张空态图的坐标裁取玻璃背景；滤镜仅作用于背景，不模糊文字与按钮。 */
@Composable
fun PrototypeEmptyGlassBackground(imageWidth: Dp, imageHeight: Dp, left: Dp, top: Dp, modifier: Modifier = Modifier) {
    val filter = remember { ColorFilter.colorMatrix(prototypeEmptyGlassMatrix()) }
    Box(modifier.clip(RectangleShape)) {
        Box(Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).requiredSize(imageWidth, imageHeight).offset(-left, -top)) {
            Image(painterResource(Res.drawable.prototype_landscape), contentDescription = null,
                modifier = Modifier.fillMaxSize().blur(22.dp), contentScale = ContentScale.Crop,
                alignment = BiasAlignment(0f, PrototypeCrop.empty * 2f - 1f), colorFilter = filter)
        }
        Box(Modifier.matchParentSize().drawBehind {
            val half = (size.width + size.height) / 4f
            val delta = Offset(half, half)
            drawRect(Brush.linearGradient(listOf(Color.White.copy(alpha = 0.20f), Color.White.copy(alpha = 0.06f)),
                start = center - delta, end = center + delta))
        })
    }
}

@Composable
fun PrototypeAvatar(size: Dp, ring: Color? = null, empty: Boolean = false) {
    val c = OreachTheme.colors
    val ringWidth = if (size <= 40.dp) 2.dp else 2.5.dp
    Box(
        Modifier.size(size).drawBehind {
            // 原型 box-shadow 是外圈，不侵占图片的裁切区域。
            if (ring != null) drawCircle(ring, radius = this.size.minDimension / 2f + ringWidth.toPx() / 2f, style = Stroke(ringWidth.toPx()))
        },
    ) {
        Box(
            Modifier.fillMaxSize().clip(CircleShape).drawBehind {
                if (empty) {
                    drawRect(c.surface3)
                } else {
                    // CSS linear-gradient(150deg, #eef2ff, #f6ecff)。
                    val half = (this.size.width * 0.5f + this.size.height * 0.8660254f) / 2f
                    val delta = Offset(half * 0.5f, half * 0.8660254f)
                    drawRect(Brush.linearGradient(listOf(Color(0xFFEEF2FF), Color(0xFFF6ECFF)), center - delta, center + delta))
                }
            },
            contentAlignment = Alignment.Center,
        ) {
            if (empty) {
                PrototypeGlyph("me", size * (if (size <= 40.dp) 0.5f else 34f / 74f), c.onSurface2, 1.6f)
            } else {
                Image(
                    painter = painterResource(Res.drawable.prototype_avatar),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    alignment = BiasAlignment(0f, PrototypeCrop.avatar * 2f - 1f),
                )
            }
        }
    }
}
