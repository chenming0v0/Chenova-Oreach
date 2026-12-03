// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

@Composable
internal fun RemoteSessionSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    label: String,
    valueLabel: String?,
    adjustWithKey: (Int) -> Float,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..100f,
    enabled: Boolean = true,
    onValueChangeFinished: ((Boolean) -> Unit)? = null,
    inControlCenter: Boolean = true,
) {
    val colors = OreachTheme.colors
    val lightMenu = inControlCenter && !colors.isDark
    val thumbOutline = if (lightMenu) {
        val position = ((value - valueRange.start) / (valueRange.endInclusive - valueRange.start)).coerceIn(0f, 1f)
        // 跟随 OreachSlider 中的 16 dp 手柄与弹簧，只为浅色菜单补描边。
        val fraction by animateFloatAsState(position, spring(stiffness = 1200f), label = "control-center-thumb")
        Modifier.drawWithContent {
            drawContent()
            val radius = 8.dp.toPx()
            val strokeWidth = 1.dp.toPx()
            drawCircle(colors.onSurface, radius = radius - strokeWidth / 2,
                center = Offset(radius + fraction * (size.width - 2 * radius), center.y), style = Stroke(strokeWidth))
        }
    } else Modifier
    OreachSlider(
        value = value, onValueChange = onValueChange, modifier = modifier.then(thumbOutline),
        valueRange = valueRange, enabled = enabled, activeColor = if (lightMenu) colors.primaryPress else colors.primary,
        trackColor = if (lightMenu) colors.onSurface2 else Color.White.copy(alpha = 0.18f),
        onValueChangeFinished = onValueChangeFinished, label = label, valueLabel = valueLabel, adjustWithKey = adjustWithKey,
    )
}
