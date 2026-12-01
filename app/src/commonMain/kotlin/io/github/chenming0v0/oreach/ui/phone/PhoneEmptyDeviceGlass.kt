// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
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
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.resources.Res
import io.github.chenming0v0.oreach.resources.prototype_portrait
import io.github.chenming0v0.oreach.ui.theme.PrototypeCrop
import io.github.chenming0v0.oreach.ui.theme.prototypeEmptyGlassMatrix
import org.jetbrains.compose.resources.painterResource

internal val phoneEmptyGlassLineHeight = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Center,
    trim = LineHeightStyle.Trim.None,
    mode = LineHeightStyle.Mode.Fixed,
)

/** 与桌面玻璃共用饱和度和裁切规则，手机及横屏使用主图的竖版素材。 */
@Composable
internal fun PhoneEmptyDeviceGlass(imageWidth: Dp, imageHeight: Dp, left: Dp, top: Dp, modifier: Modifier = Modifier) {
    val filter = remember { ColorFilter.colorMatrix(prototypeEmptyGlassMatrix()) }
    Box(modifier.clip(RectangleShape)) {
        // 先按完整主图做 cover，再平移到玻璃窗口，避免把图重新缩放到卡片尺寸。
        Box(Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).requiredSize(imageWidth, imageHeight).offset(-left, -top)) {
            Image(
                painterResource(Res.drawable.prototype_portrait), contentDescription = null,
                modifier = Modifier.fillMaxSize().blur(22.dp), contentScale = ContentScale.Crop,
                alignment = BiasAlignment(0f, PrototypeCrop.empty * 2f - 1f), colorFilter = filter,
            )
        }
        Box(Modifier.matchParentSize().drawBehind {
            val half = (size.width + size.height) / 4f
            val delta = Offset(half, half)
            drawRect(Brush.linearGradient(
                listOf(Color.White.copy(alpha = 0.20f), Color.White.copy(alpha = 0.06f)),
                start = center - delta, end = center + delta,
            ))
        })
    }
}
