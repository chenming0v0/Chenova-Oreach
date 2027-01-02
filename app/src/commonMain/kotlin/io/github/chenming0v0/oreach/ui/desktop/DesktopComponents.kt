// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.State
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.theme.PrototypeArtwork
import io.github.chenming0v0.oreach.ui.theme.PrototypeAvatar
import io.github.chenming0v0.oreach.ui.theme.PrototypeCrop
import io.github.chenming0v0.oreach.ui.theme.prototypePress
import io.github.chenming0v0.oreach.ui.theme.PrototypeSwitch
import io.github.chenming0v0.oreach.ui.theme.OreachMotion
import io.github.chenming0v0.oreach.ui.theme.LocalPrototypeMotion
import io.github.chenming0v0.oreach.ui.theme.OreachRadius
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

data class DesktopPalette(
    val sideBg: Color,
    val mainBg: Color,
    val hover: Color,
)

@Composable
fun desktopPalette(): DesktopPalette {
    val c = OreachTheme.colors
    return if (c.isDark) DesktopPalette(Color(0xFF141416), Color(0xFF0B0B0C), Color(0x0FFFFFFF))
    else DesktopPalette(Color(0xFFECEFF3), Color(0xFFF7F9FB), Color(0x0D000000))
}

@Composable
fun DTxt(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = OreachTheme.colors.onSurface,
    size: TextUnit = 14.sp,
    weight: FontWeight = FontWeight.Normal,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    align: TextAlign = TextAlign.Start,
    family: FontFamily = OreachTheme.type.fontFamily,
    lineHeight: TextUnit = size * 1.45f,
    letterSpacing: TextUnit = TextUnit.Unspecified,
) {
    BasicText(
        text = text,
        modifier = modifier,
        style = TextStyle(color = color, fontSize = size, fontWeight = weight, fontFamily = family, textAlign = align,
            lineHeight = lineHeight, letterSpacing = letterSpacing),
        maxLines = maxLines,
        overflow = overflow,
        softWrap = maxLines != 1,
    )
}

@Composable
fun DHoverBox(
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(10.dp),
    selected: Boolean = false,
    enabled: Boolean = true,
    selectedColor: Color = OreachTheme.colors.surface,
    onClick: (() -> Unit)? = null,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val palette = desktopPalette()
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val pressed by source.collectIsPressedAsState()
    val target = when {
        !enabled -> Color.Transparent
        selected -> selectedColor
        pressed -> OreachTheme.colors.surfacePressed
        hovered -> palette.hover
        else -> Color.Transparent
    }
    val bg by animateColorAsState(target, tween(OreachMotion.fastMs), label = "hover")
    Box(
        modifier
            .clip(shape)
            .background(bg)
            .hoverable(source, enabled)
            .then(if (onClick != null) Modifier.clickable(source, null, enabled, onClick = onClick) else Modifier),
        content = content,
    )
}

@Composable
fun DSurfaceRow(
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(14.dp),
    base: Color = OreachTheme.colors.surface,
    hover: Color = OreachTheme.colors.surfacePressed,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    liftOnHover: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val pressed by source.collectIsPressedAsState()
    val bg by animateColorAsState(if (!enabled) base else if (pressed) hover else if (hovered) hover else base, tween(OreachMotion.fastMs), label = "row")
    val lift by animateFloatAsState(if (liftOnHover && hovered && enabled && !LocalPrototypeMotion.current.reduced) 1f else 0f,
        tween(OreachMotion.fastMs), label = "row-lift")
    Row(
        modifier
            .then(if (liftOnHover) Modifier.graphicsLayer {
                translationY = -2.dp.toPx() * lift
                shadowElevation = 10.dp.toPx() * lift
                this.shape = shape
            } else Modifier)
            .clip(shape)
            .background(bg)
            .hoverable(source, enabled)
            .then(if (onClick != null) Modifier.clickable(source, null, enabled, onClick = onClick) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** 合并文字、角色与禁用状态；平台缓存的无障碍回调也必须读取最新门控与动作。 */
internal fun Modifier.desktopButtonSemantics(enabled: State<Boolean>, action: State<() -> Unit>): Modifier = semantics(mergeDescendants = true) {
    role = Role.Button
    if (!enabled.value) disabled()
    onClick {
        if (enabled.value) { action.value(); true } else false
    }
}

@Composable
fun DPrimaryButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: Dp = 50.dp,
    onClick: () -> Unit,
) {
    val currentEnabled = rememberUpdatedState(enabled)
    val currentAction = rememberUpdatedState(onClick)
    val source = remember { MutableInteractionSource() }
    val c = OreachTheme.colors
    Box(
        modifier.desktopButtonSemantics(currentEnabled, currentAction).prototypePress(source, enabled, OreachMotion.buttonScale)
            .height(height)
            .clip(RoundedCornerShape(OreachRadius.button))
            .background(if (enabled) c.primary else c.primaryDisabled)
            .clickable(source, null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        DTxt(text, color = if (enabled) c.onPrimary else Color(0xB8FFFFFF), size = 16.sp, weight = FontWeight.Medium)
    }
}

@Composable
fun DSecondaryButton(
    text: String,
    modifier: Modifier = Modifier,
    height: Dp = 50.dp,
    enabled: Boolean = true,
    leadingIcon: String? = null,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val currentEnabled = rememberUpdatedState(enabled)
    val currentAction = rememberUpdatedState(onClick)
    val source = remember { MutableInteractionSource() }
    val c = OreachTheme.colors
    Box(
        modifier.desktopButtonSemantics(currentEnabled, currentAction).prototypePress(source, enabled, OreachMotion.buttonScale)
            .height(height)
            .clip(RoundedCornerShape(OreachRadius.button))
            .background(if (danger) c.poor.copy(alpha = 0.14f) else c.surface3)
            .clickable(source, null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val textColor = if (!enabled) c.onSurface3 else if (danger) c.poor else c.onSurface
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            leadingIcon?.let { DIcon(it, 17.dp, textColor, 1.8f) }
            DTxt(text, color = textColor, size = 16.sp, weight = FontWeight.Medium)
        }
    }
}

@Composable
fun DSmallButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: String? = null,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val c = OreachTheme.colors
    Box(
        modifier.desktopButtonSemantics(rememberUpdatedState(enabled), rememberUpdatedState(onClick))
            .prototypePress(source, enabled, OreachMotion.buttonScale)
            .height(36.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(c.surface2)
            .clickable(source, null, enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        val tint = if (enabled) c.onSurface else c.onSurface3
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            leadingIcon?.let { DIcon(it, 16.dp, tint, 1.8f) }
            DTxt(text, color = tint, size = 14.sp, weight = FontWeight.Medium, maxLines = 1)
        }
    }
}

@Composable
fun DIconButton(
    icon: String,
    onClick: (() -> Unit)? = null,
    size: Dp = 34.dp,
    iconSize: Dp = 20.dp,
    tint: Color = OreachTheme.colors.onSurface,
    label: String? = null,
) {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val pressed by source.collectIsPressedAsState()
    val c = OreachTheme.colors
    val palette = desktopPalette()
    val bg by animateColorAsState(if (pressed) c.surfacePressed else if (hovered) palette.hover else Color.Transparent, tween(200), label = "icon-background")
    Box(
        Modifier.size(size).prototypePress(source, enabled = onClick != null, scale = OreachMotion.iconScale)
            .clip(RoundedCornerShape(size / 2)).background(bg).hoverable(source, onClick != null)
            .then(if (onClick != null) Modifier.clickable(source, null, role = Role.Button, onClick = onClick) else Modifier)
            .then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier),
        contentAlignment = Alignment.Center,
    ) { DIcon(icon, iconSize, tint) }
}

@Composable
fun DTag(text: String, color: Color) {
    Box(
        Modifier
            .height(20.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.15f))
            .padding(horizontal = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        DTxt(text, color = color, size = 11.5.sp, weight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun DBars(level: String, color: Color, width: Dp = 17.dp, height: Dp = 14.dp) {
    val active = when (level) {
        "good" -> 3; "fair" -> 2; "poor" -> 1; else -> 0
    }
    Canvas(Modifier.size(width, height)) {
        val w = 3.5f * size.minDimension / 14f
        val hs = listOf(6f, 10f, 14f).map { it * size.height / 14f }
        var x = 0f
        hs.forEachIndexed { i, h ->
            drawRoundRect(
                color = color.copy(alpha = if (i < active) 1f else 0.25f),
                topLeft = Offset(x, size.height - h),
                size = Size(w, h),
                cornerRadius = CornerRadius(w / 2f),
            )
            x += w + 2f * size.minDimension / 14f
        }
    }
}

@Composable
fun DLatency(model: DesktopModel, line: DesktopLine, size: TextUnit = 13.5.sp, measuring: Boolean = false) {
    val c = OreachTheme.colors
    val off = line.offline || !line.ok
    val ms = if (off) null else model.latOf(line)
    val level = if (off) "off" else model.level(ms)
    val color = when (level) {
        "good" -> c.good; "fair" -> c.fair; "poor" -> c.poor; else -> c.off
    }
    val label = when {
        off -> "超时"
        measuring -> "测速中"
        ms == null -> "待测速"
        else -> "$ms ms"
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DBars(level, color)
        DTxt(label, color = color, size = size, weight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
internal fun DRouteReading(model: DesktopModel, line: DesktopLine) {
    val c = OreachTheme.colors
    if (line.ok && line.base != null) {
        Column(horizontalAlignment = Alignment.End) {
            DLatency(model, line)
            DTxt(line.latencyLabel.substringBeforeLast(" · "), color = c.onSurface2, size = 11.sp)
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            when (line.latencyLabel.substringAfterLast(" · ")) {
                "离线", "超时", "不可达" -> DBars("off", c.off)
            }
            DTxt(line.latencyLabel, color = c.onSurface2, size = 12.sp)
        }
    }
}

@Composable
fun DSwitch(on: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    PrototypeSwitch(on, onChange, modifier)
}

@Composable
fun DCheck(on: Boolean, size: Dp = 22.dp) {
    val c = OreachTheme.colors
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(7.dp))
            .background(if (on) c.primary else Color.Transparent)
            .border(1.5.dp, if (on) c.primary else c.onSurface3, RoundedCornerShape(7.dp)),
        contentAlignment = Alignment.Center,
    ) {
        if (on) DIcon("check", size * 0.7f, Color.White, 3f)
    }
}

@Composable
fun DTextField(
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    password: Boolean = false,
    mono: Boolean = false,
    singleLine: Boolean = true,
    background: Color = OreachTheme.colors.let { if (it.isDark) it.surface3 else it.surface2 },
) {
    val c = OreachTheme.colors
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    BasicTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier
            .fillMaxWidth()
            .height(if (singleLine) 50.dp else 110.dp)
            .clip(RoundedCornerShape(OreachRadius.input))
            .background(background)
            .border(1.5.dp, if (focused) c.primary else Color.Transparent, RoundedCornerShape(OreachRadius.input)),
        textStyle = TextStyle(
            color = c.onSurface,
            fontSize = if (mono) 13.5.sp else 16.sp,
            fontFamily = if (mono) OreachTheme.type.monospace else OreachTheme.type.fontFamily,
            lineHeight = if (mono) 20.sp else 22.sp,
        ),
        singleLine = singleLine,
        maxLines = if (singleLine) 1 else 5,
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        cursorBrush = androidx.compose.ui.graphics.SolidColor(c.primary),
        interactionSource = source,
        decorationBox = { inner ->
            Box(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart) {
                if (value.isEmpty()) {
                    DTxt(placeholder, color = c.onSurface3, size = if (mono) 13.5.sp else 16.sp, family = if (mono) OreachTheme.type.monospace else OreachTheme.type.fontFamily)
                }
                Box(if (singleLine) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().padding(top = 13.dp)) { inner() }
            }
        },
    )
}

@Composable
fun DField(label: String, content: @Composable () -> Unit) {
    Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 14.dp)) {
        DTxt(label, color = OreachTheme.colors.onSurface2, size = 14.sp, modifier = Modifier.padding(bottom = 8.dp))
        content()
    }
}

@Composable
fun DSlider(value: Float, onChange: (Float) -> Unit, modifier: Modifier = Modifier) {
    val c = OreachTheme.colors
    var widthPx by remember { mutableStateOf(1f) }
    Box(
        modifier
            .fillMaxWidth()
            .height(26.dp)
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(Unit) {
                detectTapGestures { offset -> onChange((offset.x / widthPx).coerceIn(0f, 1f)) }
            }
            .pointerInput(Unit) {
                detectDragGestures { change, _ ->
                    onChange((change.position.x / widthPx).coerceIn(0f, 1f))
                    change.consume()
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val cy = size.height / 2f
            drawRoundRect(c.surface3, Offset(0f, cy - 2.dp.toPx()), Size(size.width, 4.dp.toPx()), CornerRadius(2.dp.toPx()))
            drawRoundRect(c.primary, Offset(0f, cy - 2.dp.toPx()), Size(size.width * value.coerceIn(0f, 1f), 4.dp.toPx()), CornerRadius(2.dp.toPx()))
            drawCircle(c.primary, 7.dp.toPx(), Offset(size.width * value.coerceIn(0f, 1f), cy))
            drawCircle(Color.White, 3.dp.toPx(), Offset(size.width * value.coerceIn(0f, 1f), cy))
        }
    }
}

@Composable
fun DDivider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(OreachTheme.colors.divider))
}

@Composable
fun DSpinner(size: Dp = 22.dp, color: Color = OreachTheme.colors.primary) {
    val transition = rememberInfiniteTransition(label = "spin")
    val angle by transition.animateFloat(0f, 360f, infiniteRepeatable(tween(800, easing = LinearEasing), RepeatMode.Restart), label = "angle")
    Canvas(Modifier.size(size)) {
        drawArc(color, angle, 270f, false, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round), topLeft = Offset(1.dp.toPx(), 1.dp.toPx()), size = Size(this.size.width - 2.dp.toPx(), this.size.height - 2.dp.toPx()))
    }
}

@Composable
fun DFingerprint(fp: String, modifier: Modifier = Modifier) {
    val groups = fp.filter { it.isDigit() || it.uppercaseChar() in 'A'..'F' }.uppercase().chunked(4)
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(OreachTheme.colors.let { if (it.isDark) it.surface3 else it.surface2 })
            .padding(horizontal = 12.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        groups.chunked(4).forEach { row ->
            Row(Modifier.fillMaxWidth().heightIn(min = 26.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                row.forEach { g ->
                    DTxt(g, modifier = Modifier.padding(horizontal = 7.dp), size = 14.5.sp, family = OreachTheme.type.monospace, color = OreachTheme.colors.onSurface)
                }
            }
        }
    }
}

@Composable
fun DCatAvatar(size: Dp, ring: Color? = null, empty: Boolean = false) {
    PrototypeAvatar(size, ring, empty)
}

@Composable
fun DArt(modifier: Modifier = Modifier, portrait: Boolean = false, shot: Boolean = false, dim: Boolean = false, positionY: Float = PrototypeCrop.desktopDetail) {
    if (!shot) {
        PrototypeArtwork(portrait, modifier, positionY, dim)
        return
    }
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        if (shot) {
            drawRect(Brush.linearGradient(listOf(Color(0xFF2A1240), Color(0xFFC2386A), Color(0xFFFF9A4D)), start = Offset(0f, h), end = Offset(w, 0f)))
            drawRoundRect(Color(0xFFF5F6FA), Offset(w * 0.1f, h * 0.14f), Size(w * 0.48f, h * 0.5f), CornerRadius(5f))
            drawRect(Color(0xFF3482FF), Offset(w * 0.1f, h * 0.14f), Size(w * 0.48f, h * 0.5f * 0.16f))
            drawRoundRect(Color(0xFF1C1C20), Offset(w * 0.46f, h * 0.32f), Size(w * 0.42f, h * 0.4f), CornerRadius(5f))
            drawRoundRect(Color(0xFF5EF29B), Offset(w * 0.46f + w * 0.42f * 0.1f, h * 0.32f + h * 0.4f * 0.22f), Size(w * 0.42f * 0.6f, h * 0.4f * 0.08f), CornerRadius(2f))
            drawRoundRect(Color(0x80FFFFFF), Offset(w * 0.46f + w * 0.42f * 0.1f, h * 0.32f + h * 0.4f * 0.43f), Size(w * 0.42f * 0.55f, h * 0.4f * 0.06f), CornerRadius(2f))
            drawRoundRect(Color(0x59FFFFFF), Offset(w * 0.46f + w * 0.42f * 0.1f, h * 0.32f + h * 0.4f * 0.6f), Size(w * 0.42f * 0.4f, h * 0.4f * 0.06f), CornerRadius(2f))
            drawRect(Color(0xC7101018), Offset(0f, h * 0.87f), Size(w, h * 0.13f))
            repeat(4) { i ->
                drawRoundRect(Color(0xBFFFFFFF), Offset(w / 2f - 20f + i * 12f, h * 0.925f), Size(6f, 6f), CornerRadius(2f))
            }
        }
        if (dim) drawRect(Color(0x66000000))
    }
}

@Composable
fun DToast(message: String) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
        Box(
            Modifier
                .padding(start = 24.dp, end = 24.dp, bottom = 36.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xF0242424))
                .padding(horizontal = 18.dp, vertical = 11.dp),
        ) {
            DTxt(message, color = Color.White, size = 14.sp, align = TextAlign.Center)
        }
    }
}

@Composable
fun DPageColumn(scroll: androidx.compose.foundation.ScrollState = rememberScrollState(), content: @Composable ColumnScope.() -> Unit) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        val inset = ((maxWidth - 380.dp) / 2f).coerceIn(12.dp, 44.dp)
        Column(
            Modifier
                .widthIn(max = 908.dp)
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .verticalScroll(scroll)
                .padding(start = inset, end = inset, top = 4.dp, bottom = 44.dp),
            content = content,
        )
    }
}

@Composable
fun DPageTitle(title: String, modifier: Modifier = Modifier, desktopStyle: Boolean = false,
    bottom: Dp = if (desktopStyle) 18.dp else 16.dp, right: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().padding(start = if (desktopStyle) 0.dp else 4.dp, end = if (desktopStyle) 0.dp else 4.dp,
            top = if (desktopStyle) 26.dp else 22.dp, bottom = bottom),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        DTxt(title, modifier = Modifier.semantics { heading() }, size = if (desktopStyle) 28.sp else 30.sp,
            weight = FontWeight.Bold, lineHeight = if (desktopStyle) 38.sp else 43.5.sp, letterSpacing = 0.5.sp)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), content = right)
    }
}

@Composable
fun DSmallTitle(text: String, modifier: Modifier = Modifier, right: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 20.dp, bottom = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        DTxt(text, color = OreachTheme.colors.onSurface2, size = 13.5.sp, weight = FontWeight.Medium)
        Spacer(Modifier.weight(1f))
        right()
    }
}

@Composable
fun DGlassCard(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Brush.linearGradient(listOf(Color(0x33FFFFFF), Color(0x0FFFFFFF), Color(0x1AFFFFFF))))
            .border(1.dp, Color(0x3DFFFFFF), RoundedCornerShape(20.dp)),
        content = content,
    )
}

@Composable
fun DSparkline(modifier: Modifier = Modifier, seed: Int = 0) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val pts = (0..12).map { i ->
            val v = 0.45f + 0.18f * kotlin.math.sin((i + seed).toFloat() * 0.9f) + 0.12f * kotlin.math.cos((i * 2 + seed).toFloat() * 0.7f)
            Offset(i / 12f * w, h * (1f - v))
        }
        val line = Path().apply {
            moveTo(pts.first().x, pts.first().y)
            pts.drop(1).forEach { lineTo(it.x, it.y) }
        }
        val fill = Path().apply {
            addPath(line)
            lineTo(w, h)
            lineTo(0f, h)
            close()
        }
        drawPath(fill, Brush.verticalGradient(listOf(Color(0x6BFFFFFF), Color(0x00FFFFFF))))
        drawPath(line, Color(0xCCFFFFFF), style = Stroke(1.6f))
    }
}

@Composable
fun DAppIcon(name: String, size: Dp = 48.dp) {
    val colors = mapOf(
        "VS Code" to Color(0xFF2F80ED), "Steam" to Color(0xFF1B2838), "浏览器" to Color(0xFF0EA5E9),
        "文件管理器" to Color(0xFFF59E0B), "终端" to Color(0xFF111827), "记事本" to Color(0xFF10B981), "画图" to Color(0xFFEC4899),
    )
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size * 0.25f)).background(colors[name] ?: Color(0xFF6366F1)),
        contentAlignment = Alignment.Center,
    ) {
        DTxt(name.take(2), color = Color.White, size = if (size > 40.dp) 14.sp else 11.sp, weight = FontWeight.Bold)
    }
}

@Composable
fun DScrollRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(modifier.horizontalScroll(rememberScrollState()), content = content)
}
