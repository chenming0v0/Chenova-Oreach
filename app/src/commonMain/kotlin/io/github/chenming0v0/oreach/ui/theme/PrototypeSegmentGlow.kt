// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.theme

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

internal fun Modifier.prototypeSegmentGlow() = drawWithCache {
    val radius = 9.dp.toPx()
    val drop = 4.dp.toPx()
    val interval = 1.dp.toPx()
    val blue = Color(0xFF3482FF)
    onDrawBehind {
        for (ring in 12 downTo 1) {
            val spread = ring * interval
            drawRoundRect(
                blue.copy(alpha = .035f * (1f - ring / 13f)),
                topLeft = Offset(-spread, drop - spread),
                size = Size(size.width + 2 * spread, size.height + 2 * spread),
                cornerRadius = CornerRadius(radius + spread),
            )
        }
    }
}
