// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.keymap

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.session.*
import io.github.chenming0v0.oreach.ui.session.Glyph
import io.github.chenming0v0.oreach.ui.session.RemotePalette
import io.github.chenming0v0.oreach.ui.theme.LocalPrototypeMotion
import io.github.chenming0v0.oreach.ui.theme.OreachMotion
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
fun KeymapLayer(
    state: KeymapState,
    input: RemoteInputController,
    onFunction: (KeymapFunction) -> Unit,
    modifier: Modifier = Modifier,
    pointerCaptured: Boolean? = null,
    onHaptic: (() -> Unit)? = null,
) {
    if (!state.on && !state.edit) return
    val hidden = !state.edit && state.v3d.autoHide && pointerCaptured == false
    BoxWithConstraints(modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        if (state.edit) Box(Modifier.fillMaxSize().pointerInput(state) { detectTapGestures { state.select(null) } })
        if (!state.edit && state.v3d.on && pointerCaptured == true && input.enabled) {
            KeymapViewControl(state, input, widthPx, heightPx)
        }
        if (!hidden) state.keys.forEachIndexed { index, mapped -> key(mapped.id) {
            val factor = 1f + state.scale / 200f
            val w = keyWidth(mapped) * factor
            val h = keyHeight(mapped) * factor
            val wPx = with(density) { w.toPx() }
            val hPx = with(density) { h.toPx() }
            var pressed by remember { mutableStateOf(false) }
            var drag by remember { mutableStateOf(Offset.Zero) }
            val reduced = LocalPrototypeMotion.current.reduced
            val intro = remember(reduced) { Animatable(if (reduced || state.edit) 1f else 0f) }
            LaunchedEffect(intro) {
                if (intro.value < 1f) intro.animateTo(1f, tween(500, delayMillis = index % 3 * 40, easing = OreachMotion.spring))
            }
            Box(
                Modifier.offset { IntOffset((mapped.x / 100f * widthPx - wPx / 2f).roundToInt(), (mapped.y / 100f * heightPx - hPx / 2f).roundToInt()) }
                    .size(w, h)
                    .pointerInput(input, mapped, state.edit, input.enabled, state.scale, widthPx, heightPx) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            down.consume()
                            val owner = Any()
                            var total = Offset.Zero
                            var released = false
                            pressed = true
                            fun update(position: Offset) {
                                input.press(owner, keymapButtons(mapped, (position.x - size.width / 2f) / (size.width / 2f),
                                    (position.y - size.height / 2f) / (size.height / 2f)))
                            }
                            try {
                                if (!state.edit && input.enabled) {
                                    update(down.position)
                                    if (state.vibrate) onHaptic?.invoke()
                                    if (mapped.type == KeymapKeyType.WHEEL) input.scroll(vertical = if (down.position.y < size.height / 2) 120 else -120)
                                }
                                while (true) {
                                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                    change.consume()
                                    if (!change.pressed) { released = true; break }
                                    total += change.position - change.previousPosition
                                    if (state.edit) drag = total
                                    else if (change.position.x !in 0f..size.width.toFloat() || change.position.y !in 0f..size.height.toFloat()) break
                                    else if (mapped.type == KeymapKeyType.JOY) update(change.position)
                                }
                            } finally { input.release(owner); pressed = false; drag = Offset.Zero }
                            if (state.edit && released) {
                                if (total.getDistance() > 4.dp.toPx()) {
                                    state.moveKey(mapped.id, mapped.x + total.x / widthPx * 100, mapped.y + total.y / heightPx * 100)
                                    state.select(mapped.id)
                                } else state.toggleSelection(mapped.id)
                            } else if (released && input.enabled && mapped.type == KeymapKeyType.FN) {
                                when (mapped.icon) {
                                    "keyboard" -> onFunction(KeymapFunction.KEYBOARD)
                                    "eye-off" -> onFunction(KeymapFunction.HIDE_KEYS)
                                    "desk" -> input.chord("Win+D")
                                    "image" -> input.chord("Ctrl+Alt+A")
                                }
                            }
                        }
                    },
            ) {
                KeymapKeyView(mapped, state, pressed, drag, intro.value)
                if (state.edit && state.selectedId == mapped.id) {
                    val joystick = mapped.type == KeymapKeyType.JOY
                    val entry = remember(reduced) { Animatable(if (reduced) 1f else 0f) }
                    LaunchedEffect(entry) { if (!reduced) entry.animateTo(1f, tween(400, easing = OreachMotion.spring)) }
                    Box(
                        Modifier.align(Alignment.TopEnd)
                            .offset(x = if (joystick) (-8).dp else 6.dp, y = if (joystick) 8.dp else (-6).dp).size(20.dp)
                            .graphicsLayer {
                                scaleX = .4f + .6f * entry.value
                                scaleY = scaleX
                                alpha = entry.value.coerceIn(0f, 1f)
                            }
                            .shadow(3.dp, CircleShape)
                            .background(RemotePalette.red, CircleShape).semantics { contentDescription = "删除" }
                            .clickable(role = Role.Button) { state.deleteKey(mapped.id) },
                        contentAlignment = Alignment.Center,
                    ) { Glyph("close", 11.dp, Color.White, 3f) }
                }
            }
        } }
    }
}

/** 3D模式由原生鼠标捕获状态启用；覆盖层拥有指针，底层必须关闭原生指针发送。 */
@Composable
private fun KeymapViewControl(state: KeymapState, input: RemoteInputController, width: Float, height: Float) {
    Box(Modifier.fillMaxSize().pointerInput(input, state.v3d, state.sensitivity, input.enabled, width, height) {
        awaitEachGesture {
            val down = awaitFirstDown()
            if (state.v3d.area == "right" && down.position.x < size.width / 2) return@awaitEachGesture
            down.consume()
            val owner = Any()
            var distance = 0f
            var released = false
            val button = when (state.v3d.mode) {
                "left" -> RemoteMouseButton.LEFT; "right" -> RemoteMouseButton.RIGHT; "mid" -> RemoteMouseButton.MIDDLE; else -> null
            }
            try {
                if (!state.v3d.noTap) button?.let { input.press(owner, listOf(RemoteButton.Mouse(it))) }
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    change.consume()
                    if (!change.pressed) { released = true; break }
                    val delta = change.position - change.previousPosition
                    distance += delta.getDistance()
                    if (state.v3d.noTap && distance > 4.dp.toPx()) button?.let { input.press(owner, listOf(RemoteButton.Mouse(it))) }
                    val sensitivity = state.sensitivity / 50f
                    input.move(delta.x / width * state.v3d.x / 40f * sensitivity, delta.y / height * state.v3d.y / 30f * sensitivity)
                }
            } finally { input.release(owner) }
            if (released && button == null && !state.v3d.noTap && distance < 4.dp.toPx())
                input.tap(listOf(RemoteButton.Mouse(RemoteMouseButton.LEFT)))
        }
    })
}

private fun keyWidth(key: KeymapKey): Dp = when (key.type) {
    KeymapKeyType.JOY -> 116.dp
    KeymapKeyType.WHEEL -> 28.dp
    KeymapKeyType.KEY -> if (key.label.length >= 5) max(40f, 24f + key.label.length * 7.6f).dp else 40.dp
    else -> 40.dp
}

private fun keyHeight(key: KeymapKey): Dp = when (key.type) {
    KeymapKeyType.JOY -> 116.dp
    KeymapKeyType.WHEEL -> 66.dp
    else -> 40.dp
}

@Composable
private fun KeymapKeyView(
    key: KeymapKey,
    state: KeymapState,
    pressed: Boolean,
    dragOffset: Offset,
    intro: Float,
) {
    val pressScale by animateFloatAsState(
        when {
            pressed && state.edit -> 1.12f
            pressed && key.type != KeymapKeyType.JOY -> 0.9f
            else -> 1f
        },
        spring(dampingRatio = 0.48f, stiffness = 900f),
        label = "km-press",
    )
    val selected = state.edit && state.selectedId == key.id
    val wide = key.type == KeymapKeyType.KEY && key.label.length >= 5
    val shape = when {
        wide -> RoundedCornerShape(20.dp)
        key.type == KeymapKeyType.WHEEL -> RoundedCornerShape(14.dp)
        else -> CircleShape
    }
    val corner = when {
        wide -> 20.dp
        key.type == KeymapKeyType.WHEEL -> 14.dp
        else -> null
    }
    val borderColor = when {
        selected -> RemotePalette.blue
        state.edit -> Color(0xE680AAFF)
        key.type == KeymapKeyType.JOY -> RemotePalette.white40
        else -> Color.White.copy(alpha = 0.5f)
    }
    val background = when {
        pressed && !state.edit && key.type != KeymapKeyType.JOY -> RemotePalette.blue.copy(alpha = 0.6f)
        key.type == KeymapKeyType.JOY -> Color.Transparent
        else -> Color(0x801E1E24)
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = pressScale * (.3f + .7f * intro)
                scaleY = scaleX
                translationX = dragOffset.x
                translationY = dragOffset.y
                alpha = (state.alpha / 100f).coerceIn(0.2f, 1f) * intro.coerceIn(0f, 1f)
                if (selected) compositingStrategy = CompositingStrategy.ModulateAlpha
            }
            .background(background, shape)
            .then(if (state.edit && !selected) Modifier.keymapDashedOutline(borderColor, corner) else Modifier.border(1.5.dp, borderColor, shape))
            .then(if (selected) Modifier.drawGlow(corner) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        when (key.type) {
            KeymapKeyType.KEY -> BasicText(
                key.label,
                style = TextStyle(fontFamily = OreachTheme.type.fontFamily,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                ),
            )
            KeymapKeyType.WHEEL -> WheelGlyph()
            KeymapKeyType.MOUSE -> MouseGlyph(
                side = key.label,
                size = 24.dp,
                tint = Color.White,
            )
            KeymapKeyType.JOY -> JoypadGlyph(label = key.label, pressed = pressed && !state.edit)
            KeymapKeyType.FN -> Glyph(key.icon ?: "apps", 18.dp, Color.White, 1.8f)
        }

    }
}

internal fun Modifier.keymapDashedOutline(tint: Color, corner: Dp? = null): Modifier = drawWithCache {
    val stroke = 1.5.dp.toPx()
    val radius = (corner?.toPx() ?: size.minDimension / 2f) - stroke / 2f
    val style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.dp.toPx())))
    onDrawBehind {
        drawRoundRect(tint, Offset(stroke / 2f, stroke / 2f), Size(size.width - stroke, size.height - stroke),
            CornerRadius(radius), style = style)
    }
}

private fun Modifier.drawGlow(corner: Dp?): Modifier = drawBehind {
    val spread = 4.dp.toPx()
    val radius = corner?.toPx() ?: size.minDimension / 2f
    drawRoundRect(
        color = RemotePalette.blue.copy(alpha = 0.3f),
        topLeft = Offset(-spread / 2f, -spread / 2f),
        size = Size(size.width + spread, size.height + spread),
        cornerRadius = CornerRadius(radius + spread / 2f),
        style = Stroke(width = spread),
    )
}

@Composable
private fun WheelGlyph() {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceEvenly,
    ) {
        Glyph("chev-u", 14.dp, Color.White, 2.6f)
        Box(Modifier.size(7.dp).background(RemotePalette.blue, CircleShape))
        Glyph("chev-d", 14.dp, Color.White, 2.6f)
    }
}

@Composable
fun MouseGlyph(
    side: String,
    size: Dp,
    tint: Color,
    active: Color = RemotePalette.blue,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier.size(size)) {
        val unit = this.size.minDimension / 24f
        val bodyTop = 3f * unit
        val bodyLeft = 6.5f * unit
        val bodyW = 11f * unit
        val bodyH = 18f * unit
        if (side == "L") {
            drawPath(
                path = Path().apply {
                    moveTo(12f * unit, 3.4f * unit)
                    cubicTo(9.183f * unit, 3.4f * unit, 6.9f * unit, 5.683f * unit, 6.9f * unit, 8.5f * unit)
                    lineTo(6.9f * unit, 9.3f * unit)
                    lineTo(12f * unit, 9.3f * unit)
                    close()
                },
                color = active,
            )
        } else if (side == "R") {
            drawPath(
                path = Path().apply {
                    moveTo(12f * unit, 3.4f * unit)
                    cubicTo(14.817f * unit, 3.4f * unit, 17.1f * unit, 5.683f * unit, 17.1f * unit, 8.5f * unit)
                    lineTo(17.1f * unit, 9.3f * unit)
                    lineTo(12f * unit, 9.3f * unit)
                    close()
                },
                color = active,
            )
        } else {
            drawRect(
                color = active,
                topLeft = Offset(10.6f * unit, 5.2f * unit),
                size = Size(2.8f * unit, 3.6f * unit),
            )
        }
        drawRoundRect(
            color = tint,
            topLeft = Offset(bodyLeft, bodyTop),
            size = Size(bodyW, bodyH),
            cornerRadius = CornerRadius(5.5f * unit, 5.5f * unit),
            style = Stroke(width = 1.8f * unit),
        )
        drawLine(
            color = tint,
            start = Offset(12f * unit, bodyTop),
            end = Offset(12f * unit, 9.5f * unit),
            strokeWidth = 1.8f * unit,
        )
        drawLine(
            color = tint,
            start = Offset(bodyLeft, 9.5f * unit),
            end = Offset(bodyLeft + bodyW, 9.5f * unit),
            strokeWidth = 1.8f * unit,
        )
    }
}

@Composable
private fun JoypadGlyph(label: String, pressed: Boolean) {
    val directions = if (label == "WASD") listOf("W", "A", "S", "D") else listOf("↑", "←", "↓", "→")
    val knobOffset by animateFloatAsState(
        if (pressed) 1f else 0f,
        spring(dampingRatio = 0.5f, stiffness = 900f),
        label = "joy-knob",
    )
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    0f to Color.White.copy(alpha = 0.06f),
                    0.30f to Color.White.copy(alpha = 0.06f),
                    0.31f to Color(0x6B1E1E24),
                    1f to Color(0x6B1E1E24),
                    radius = this.size.minDimension / 2f,
                ),
                radius = this.size.minDimension / 2f,
            )
        }
        BasicText(
            directions[0],
            modifier = Modifier.align(Alignment.TopCenter).offset(y = 6.dp),
            style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White),
        )
        BasicText(
            directions[1],
            modifier = Modifier.align(Alignment.CenterStart).offset(x = 10.dp),
            style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White),
        )
        BasicText(
            directions[2],
            modifier = Modifier.align(Alignment.BottomCenter).offset(y = (-6).dp),
            style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White),
        )
        BasicText(
            directions[3],
            modifier = Modifier.align(Alignment.CenterEnd).offset(x = (-10).dp),
            style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White),
        )
        Box(
            modifier = Modifier
                .offset(x = (knobOffset * 12).dp, y = (-knobOffset * 12).dp)
                .size(38.dp)
                .background(Color(0x29FFFFFF), CircleShape)
                .border(1.5.dp, Color.White.copy(alpha = 0.5f), CircleShape),
        )
    }
}
