// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.theme

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.resources.Res
import io.github.chenming0v0.oreach.resources.prototype_landscape
import org.jetbrains.compose.resources.painterResource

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
