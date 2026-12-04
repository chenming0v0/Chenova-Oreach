// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.theme

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Stable
internal class PrototypeIndicator {
    private val positions = mutableStateMapOf<Any, Pair<Float, Float>>()

    fun anchor(key: Any): Modifier = Modifier.onGloballyPositioned { coordinates ->
        positions[key] = coordinates.positionInParent().x to coordinates.size.width.toFloat()
    }

    @Composable
    fun Track(selected: Any?, color: Color, height: Dp, modifier: Modifier = Modifier,
        maxWidth: Dp = Dp.Unspecified, corner: Dp = 2.dp, motion: FiniteAnimationSpec<Float>? = null) {
        val target = positions[selected ?: return] ?: return
        val density = LocalDensity.current
        val limit = if (maxWidth == Dp.Unspecified) target.second else with(density) { maxWidth.toPx() }
        val width = minOf(target.second, limit)
        val targetX = target.first + (target.second - width) / 2f
        val animation = if (LocalPrototypeMotion.current.reduced) snap<Float>() else motion ?: tween(280, easing = OreachMotion.out)
        val animatedX by animateFloatAsState(targetX, animation, label = "indicator-position")
        val animatedWidth by animateFloatAsState(width, animation, label = "indicator-width")
        Box(modifier.absoluteOffset { IntOffset(animatedX.roundToInt(), 0) }
            .width(with(density) { animatedWidth.coerceAtLeast(0f).toDp() }).height(height)
            .background(color, RoundedCornerShape(corner)))
    }
}

@Composable
internal fun rememberPrototypeIndicator(): PrototypeIndicator = remember { PrototypeIndicator() }
