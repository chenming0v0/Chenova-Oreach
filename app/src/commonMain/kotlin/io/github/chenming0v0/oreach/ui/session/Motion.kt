// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 原型 css/motion.css 的曲线；Compose 的弹簧动画与它视觉接近。 */
object OreachEase {
    val out: Easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
    val io: Easing = CubicBezierEasing(0.65f, 0f, 0.35f, 1f)
    val spring: Easing = CubicBezierEasing(0.34f, 1.3f, 0.64f, 1f)
    val bounce: Easing = CubicBezierEasing(0.34f, 1.56f, 0.64f, 1f)
}

/** 0→1 的循环进度，用于扫描线、呼吸光点、扫光。 */
@Composable
fun rememberLoopFraction(durationMs: Int, delayMs: Int = 0, alternate: Boolean = false): Float {
    val transition = rememberInfiniteTransition(label = "oreach-loop")
    val value by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMs, delayMs, LinearEasing),
            repeatMode = if (alternate) RepeatMode.Reverse else RepeatMode.Restart,
        ),
        label = "oreach-loop-value",
    )
    return value
}

@Composable
fun rememberPressScale(
    source: InteractionSource,
    pressedScale: Float = 0.93f,
    enabled: Boolean = true,
): Float {
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (enabled && pressed) pressedScale else 1f,
        animationSpec = spring(dampingRatio = 0.42f, stiffness = 780f),
        label = "oreach-press-scale",
    )
    return scale
}

/** 按下缩小、松手回弹的容器；用于所有可点的小卡片。 */
@Composable
fun SinkBox(
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    pressedScale: Float = 0.93f,
    shape: Shape = RoundedCornerShape(12.dp),
    color: Color = Color.Transparent,
    content: @Composable BoxScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction, pressedScale, enabled)
    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(color)
            .then(if (onClick == null) Modifier else Modifier.clickable(
                interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick,
            )),
        content = content,
    )
}

/** 小圆点呼吸：在线、被控中、远控连接都复用。 */
@Composable
fun GlowDot(color: Color, size: Dp = 6.dp, modifier: Modifier = Modifier) {
    val t = rememberLoopFraction(2400)
    val phase = (1f - kotlin.math.abs(t * 2f - 1f)).coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = 0.86f + phase * 0.35f
                scaleY = 0.86f + phase * 0.35f
                alpha = 0.72f + phase * 0.28f
            }
            .clip(RoundedCornerShape(size))
            .background(color),
    )
}

/** 折叠条 / 面板右上角的小箭头。 */
@Composable
fun Chevron(down: Boolean, tint: Color, size: Dp = 16.dp, modifier: Modifier = Modifier) {
    Glyph(if (down) "chev-d" else "chev-u", size, tint, 2.2f, modifier)
}
