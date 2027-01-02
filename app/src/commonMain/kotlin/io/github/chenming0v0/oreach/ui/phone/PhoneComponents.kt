// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.State
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.theme.PrototypeGlyph
import io.github.chenming0v0.oreach.ui.theme.PrototypeRefreshMark
import io.github.chenming0v0.oreach.ui.theme.PrototypeArtwork
import io.github.chenming0v0.oreach.ui.theme.PrototypeAvatar
import io.github.chenming0v0.oreach.ui.theme.PrototypeCrop
import io.github.chenming0v0.oreach.ui.theme.PrototypeRouteBackground
import io.github.chenming0v0.oreach.ui.theme.PrototypeModal
import io.github.chenming0v0.oreach.ui.theme.ReportPrototypeModalTitle
import io.github.chenming0v0.oreach.ui.theme.prototypePress
import io.github.chenming0v0.oreach.ui.theme.OreachColors
import io.github.chenming0v0.oreach.ui.theme.PrototypeSwitch
import io.github.chenming0v0.oreach.ui.theme.OreachMotion
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.theme.buttonShape
import io.github.chenming0v0.oreach.ui.theme.cardShape

object PhoneType {
    val largeTitle = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = 0.5.sp)
    val pageName = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 26.sp, lineHeight = 32.sp)
    val routeName = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight(650), fontSize = 23.sp, lineHeight = 28.sp, letterSpacing = 0.3.sp)
    val dialogTitle = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 24.sp)
    val cardTitle = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 17.sp, lineHeight = 22.sp)
    val rowTitle = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 22.sp)
    val body = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp)
    val bodyTight = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp)
    val small = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 13.5.sp, lineHeight = 20.sp)
    val caption = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 12.5.sp, lineHeight = 18.sp)
    val micro = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 11.5.sp, lineHeight = 14.sp)
    val label = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp)
    val labelMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp)
    val button = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 22.sp)
    val buttonSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 13.5.sp, lineHeight = 18.sp)
    val input = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 22.sp)
    val monoInput = TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Normal, fontSize = 13.5.sp, lineHeight = 19.sp)
    val mono = TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 22.1.sp)
    val monoLarge = TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Normal, fontSize = 14.5.sp, lineHeight = 26.sp, letterSpacing = 0.5.sp)
    val nav = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 11.5.sp, lineHeight = 14.sp)
}

@Composable
fun PText(
    text: String,
    style: TextStyle = PhoneType.body,
    color: Color = OreachTheme.colors.onSurface,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    textAlign: TextAlign = TextAlign.Start,
) {
    BasicText(
        text = text,
        modifier = modifier,
        style = style.copy(
            color = color,
            textAlign = textAlign,
            fontFamily = when (style.fontFamily) {
                FontFamily.Monospace -> OreachTheme.type.monospace
                null, FontFamily.SansSerif -> OreachTheme.type.fontFamily
                else -> style.fontFamily
            },
        ),
        maxLines = maxLines,
        overflow = overflow,
    )
}

/* ------------------------------------------------------------------ */
/* 手绘图标                                                             */
/* ------------------------------------------------------------------ */

@Composable
fun PhoneIcon(name: String, size: Dp, tint: Color, stroke: Float = 1.8f) {
    PrototypeGlyph(name, size, tint, stroke)
}

@Suppress("UNUSED_PARAMETER")
@Composable
fun AndroidMark(size: Dp, tint: Color, eyeColor: Color) {
    // 原型用透明遮罩呈现眼睛孔洞，保留参数以兼容既有调用。
    PrototypeGlyph("android", size, tint)
}

@Composable
fun SourceSquare(kind: SourceKind, size: Dp = 30.dp, active: Boolean = true, icon: String? = null) {
    val c = OreachTheme.colors
    val color = if (!active) c.off else sourceColor(kind, c)
    Box(
        Modifier.size(size).clip(RoundedCornerShape(if (size < 26.dp) 7.dp else 9.dp)).background(color),
        contentAlignment = Alignment.Center,
    ) {
        PhoneIcon(icon ?: kind.icon, if (size < 26.dp) 14.dp else 18.dp, Color.White, 2f)
    }
}

fun sourceColor(kind: SourceKind, colors: OreachColors): Color = when (kind) {
    SourceKind.Official -> colors.srcOfficial
    SourceKind.Server -> colors.srcServer
    SourceKind.Tailscale -> colors.srcTs
    SourceKind.None -> colors.off
}

fun levelColor(level: String, colors: OreachColors): Color = when (level) {
    "good" -> colors.good
    "fair" -> colors.fair
    "poor" -> colors.poor
    else -> colors.off
}

@Composable
fun PhoneTag(text: String, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier.heightIn(min = 20.dp).clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.15f)).padding(horizontal = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        PText(text, PhoneType.micro.copy(fontWeight = FontWeight.Medium), color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun SignalBars(level: String, color: Color, height: Dp = 14.dp) {
    val active = when (level) {
        "good" -> 3
        "fair" -> 2
        "poor" -> 1
        else -> 0
    }
    Canvas(Modifier.height(height).width(height / 14f * 14.5f)) {
        val barWidth = 3.5f * (size.height / 14f)
        val heights = listOf(6f, 10f, 14f)
        heights.forEachIndexed { index, h ->
            val alpha = if (index < active) 1f else 0.25f
            drawRoundRect(
                color = color.copy(alpha = color.alpha * alpha),
                topLeft = Offset(index * 5.5f * (size.height / 14f), size.height - h * (size.height / 14f)),
                size = Size(barWidth, h * (size.height / 14f)),
                cornerRadius = CornerRadius(2f * (size.height / 14f)),
            )
        }
    }
}

@Composable
fun PhoneLatency(ms: Int?, level: String, offline: Boolean, measuring: Boolean) {
    val c = OreachTheme.colors
    val color = if (offline) c.off else levelColor(level, c)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SignalBars(level, color)
        PText(
            text = when {
                offline -> "超时"
                measuring -> "测速中"
                else -> "${ms ?: "--"} ms"
            },
            style = PhoneType.buttonSmall.copy(fontFeatureSettings = "tnum"),
            color = color,
            maxLines = 1,
        )
    }
}

/* ------------------------------------------------------------------ */
/* 按压反馈与按钮                                                       */
/* ------------------------------------------------------------------ */

@Composable
fun Pressable(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    scale: Float = OreachMotion.pressScale,
    onClick: () -> Unit,
    content: @Composable BoxScope.(Boolean) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        modifier = modifier
            .prototypePress(interaction, enabled, scale)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick),
    ) {
        content(pressed)
    }
}

/** 合并文字、角色与禁用状态；平台缓存的无障碍回调也必须读取最新门控与动作。 */
internal fun Modifier.phoneButtonSemantics(enabled: State<Boolean>, action: State<() -> Unit>): Modifier = semantics(mergeDescendants = true) {
    role = Role.Button
    if (!enabled.value) disabled()
    onClick {
        if (enabled.value) { action.value(); true } else false
    }
}

@Composable
fun PhoneButton(
    text: String,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    enabled: Boolean = true,
    leadingIcon: String? = null,
    background: Color? = null,
    textColor: Color? = null,
    onClick: () -> Unit,
) {
    val currentEnabled = rememberUpdatedState(enabled)
    val currentAction = rememberUpdatedState(onClick)
    val c = OreachTheme.colors
    val bg = when {
        background != null -> background
        primary && !enabled -> c.primaryDisabled
        primary -> c.primary
        else -> c.surface3
    }
    val fg = textColor ?: when {
        primary && !enabled -> Color.White.copy(alpha = 0.72f)
        primary -> c.onPrimary
        else -> c.onSurface
    }
    Pressable(modifier = modifier.height(50.dp).phoneButtonSemantics(currentEnabled, currentAction), enabled = enabled, scale = 0.96f, onClick = onClick) {
        Row(
            Modifier.fillMaxSize().clip(buttonShape()).background(bg),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leadingIcon != null) {
                PhoneIcon(leadingIcon, 18.dp, fg, 1.8f)
                Spacer(Modifier.width(6.dp))
            }
            PText(text, PhoneType.button, fg, maxLines = 1)
        }
    }
}

@Composable
fun PhoneMiniButton(text: String, onClick: () -> Unit) {
    val c = OreachTheme.colors
    Pressable(Modifier.height(30.dp).clip(RoundedCornerShape(15.dp)).background(c.primaryWeak), onClick = onClick) {
        Box(Modifier.fillMaxHeight().padding(horizontal = 13.dp), contentAlignment = Alignment.Center) {
            PText(text, PhoneType.buttonSmall, c.primary, maxLines = 1)
        }
    }
}

@Composable
fun PhoneIconButton(icon: String, size: Dp = 34.dp, iconSize: Dp = 20.dp, tint: Color? = null, label: String? = null, onClick: () -> Unit) {
    val c = OreachTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        Modifier.size(size).prototypePress(interaction, scale = OreachMotion.iconScale).clip(CircleShape).background(if (pressed) c.surfacePressed else Color.Transparent)
            .clickable(interaction, null, role = Role.Button, onClick = onClick)
            .then(if (label == null) Modifier else Modifier.semantics { contentDescription = label }),
        contentAlignment = Alignment.Center,
    ) {
        PhoneIcon(icon, iconSize, tint ?: c.onSurface2, 1.8f)
    }
}

@Composable
fun PhoneSwitch(on: Boolean, onToggle: () -> Unit, enabled: Boolean = true, label: String? = null) {
    PrototypeSwitch(on, onChange = { onToggle() }, enabled = enabled,
        modifier = if (label == null) Modifier else Modifier.semantics { contentDescription = label })
}

/* ------------------------------------------------------------------ */
/* 卡片、行、标题                                                       */
/* ------------------------------------------------------------------ */

@Composable
fun PhoneCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(cardShape()).background(OreachTheme.colors.surface), content = content)
}

@Composable
fun RowDivider(insetStart: Dp = 62.dp) {
    Box(Modifier.fillMaxWidth().padding(start = insetStart).height(1.dp).background(OreachTheme.colors.divider))
}

@Composable
fun PhoneRow(
    title: String,
    modifier: Modifier = Modifier,
    sub: String? = null,
    icon: String? = null,
    iconTint: Color? = null,
    iconContent: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    divider: Boolean = false,
    contentStart: Dp = 18.dp,
    contentEnd: Dp = 16.dp,
    verticalPadding: Dp = 14.dp,
    subSuffix: String? = null,
    sourceTag: (@Composable () -> Unit)? = null,
    end: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = OreachTheme.colors
    val inner: @Composable (Boolean) -> Unit = { pressed ->
        Row(
            (if (onClick == null) modifier else Modifier).fillMaxWidth().heightIn(min = 66.dp)
                .background(if (pressed) c.surfacePressed else Color.Transparent)
                .drawBehind {
                    if (divider) {
                        val inset = if (icon == null && iconContent == null) 18.dp.toPx() else 62.dp.toPx()
                        drawRect(c.divider, Offset(inset, 0f), Size((size.width - inset).coerceAtLeast(0f), 1.dp.toPx()))
                    }
                }
                .padding(start = contentStart, end = contentEnd, top = verticalPadding, bottom = verticalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when {
                iconContent != null -> iconContent()
                icon != null -> Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                    PhoneIcon(icon, 24.dp, iconTint ?: c.onSurface, 1.8f)
                }
            }
            Column(Modifier.weight(1f)) {
                PText(title, PhoneType.rowTitle, if (enabled) c.onSurface else c.onSurface3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (sourceTag != null) {
                    Spacer(Modifier.height(3.dp))
                    sourceTag()
                }
                if (sub != null) {
                    Spacer(Modifier.height(3.dp))
                    val subStyle = PhoneType.small.copy(fontSize = 13.sp, lineHeight = 18.sp)
                    if (subSuffix == null) {
                        PText(sub, subStyle, c.onSurface2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    } else Row {
                        PText(sub, subStyle, c.onSurface2, modifier = Modifier.weight(1f, fill = false),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        PText(" · $subSuffix", subStyle, c.onSurface2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (end != null) Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                content = end,
            )
        }
    }
    if (onClick != null) {
        Pressable(modifier.fillMaxWidth(), enabled = enabled, scale = 1f, onClick = onClick) { pressed -> inner(pressed) }
    } else {
        inner(false)
    }
}

internal fun phonePageHorizontalPadding(width: Dp): Dp = maxOf(16.dp, (width - 760.dp) / 2f)

@Composable
fun PhonePageColumn(scroll: androidx.compose.foundation.ScrollState = rememberScrollState(), content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll)
                .padding(horizontal = phonePageHorizontalPadding(maxWidth))
                .padding(bottom = 28.dp),
            content = content,
        )
    }
}

@Composable
fun LargeTitle(title: String, modifier: Modifier = Modifier, end: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 14.dp, bottom = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        PText(title, PhoneType.largeTitle, modifier = Modifier.semantics { heading() }, maxLines = 1)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), content = end)
    }
}

@Composable
fun PillButton(text: String, icon: String? = null, iconSize: Dp = 20.dp, iconStroke: Float = 1.7f, onClick: () -> Unit) {
    val c = OreachTheme.colors
    Pressable(Modifier.height(40.dp).clip(RoundedCornerShape(20.dp)).background(c.surface), scale = 0.93f, onClick = onClick) {
        Row(Modifier.height(40.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (icon != null) PhoneIcon(icon, iconSize, c.onSurface, iconStroke)
            PText(text, PhoneType.body.copy(fontWeight = FontWeight.Medium), c.onSurface, maxLines = 1)
        }
    }
}

@Composable
fun SmallTitle(text: String, modifier: Modifier = Modifier, end: @Composable RowScope.() -> Unit = {}) {
    val c = OreachTheme.colors
    Row(
        modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 20.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        PText(text, PhoneType.small.copy(fontWeight = FontWeight.Medium), c.onSurface2)
        end()
    }
}

@Composable
fun Footnote(text: String, modifier: Modifier = Modifier, center: Boolean = false) {
    PText(
        text,
        PhoneType.caption.copy(lineHeight = 20.625.sp),
        OreachTheme.colors.onSurface2,
        modifier = modifier.padding(start = 10.dp, end = 10.dp, top = 12.dp, bottom = 4.dp),
        textAlign = if (center) TextAlign.Center else TextAlign.Start,
    )
}

/* ------------------------------------------------------------------ */
/* 输入框                                                              */
/* ------------------------------------------------------------------ */

@Composable
fun PhoneTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    mono: Boolean = false,
    numeric: Boolean = false,
    password: Boolean = false,
    maxLength: Int = Int.MAX_VALUE,
    background: Color? = null,
) {
    val c = OreachTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(14.dp)
    val inputStyle = (if (mono) PhoneType.monoInput else PhoneType.input).copy(
        fontFamily = if (mono) OreachTheme.type.monospace else OreachTheme.type.fontFamily,
        fontFeatureSettings = if (numeric) "tnum" else null,
    )
    BasicTextField(
        value = value,
        onValueChange = { if (it.length <= maxLength) onValueChange(it) },
        modifier = modifier.fillMaxWidth().height(50.dp),
        singleLine = true,
        textStyle = inputStyle.copy(color = c.onSurface),
        cursorBrush = SolidColor(c.primary),
        interactionSource = interaction,
        keyboardOptions = KeyboardOptions(
            keyboardType = when {
                numeric -> KeyboardType.Number
                password -> KeyboardType.Password
                else -> KeyboardType.Text
            },
        ),
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        decorationBox = { inner ->
            Box(
                Modifier.fillMaxSize().clip(shape)
                    .background(background ?: if (c.isDark) c.surface3 else c.surface2)
                    .border(1.5.dp, if (focused) c.primary else Color.Transparent, shape)
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) PText(placeholder, inputStyle, c.onSurface3, maxLines = 1)
                inner()
            }
        },
    )
}

@Composable
fun FieldBlock(label: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 14.dp)) {
        PText(label, PhoneType.label, OreachTheme.colors.onSurface2)
        Spacer(Modifier.height(8.dp))
        content()
    }
}

/* ------------------------------------------------------------------ */
/* 弹窗外壳与弹窗内的通用件                                             */
/* ------------------------------------------------------------------ */

@Composable
fun PhoneDialog(wide: Boolean = false, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    var visible by remember { mutableStateOf(true) }
    PrototypeModal(visible = visible, onDismiss = { visible = false }, onHidden = onDismiss, wide = wide, content = content)
}

@Composable
fun DialogTitle(text: String, compact: Boolean = true, accessory: (@Composable () -> Unit)? = null) {
    ReportPrototypeModalTitle(text)
    val inset = if (accessory == null) 24.dp else 52.dp
    Box(Modifier.fillMaxWidth()) {
        PText(text, PhoneType.dialogTitle, modifier = Modifier.fillMaxWidth()
            .padding(start = inset, end = inset, top = if (compact) 0.dp else 6.dp, bottom = 6.dp),
            textAlign = TextAlign.Center)
        if (accessory != null) Box(Modifier.align(Alignment.TopEnd).padding(end = 18.dp)) { accessory() }
    }
}

@Composable
fun DialogDesc(text: String, modifier: Modifier = Modifier, bottomPadding: Dp = 16.dp) {
    PText(
        text, PhoneType.small.copy(lineHeight = 21.6.sp), OreachTheme.colors.onSurface2,
        modifier = modifier.fillMaxWidth().padding(start = 28.dp, end = 28.dp, top = 4.dp, bottom = bottomPadding),
        textAlign = TextAlign.Center,
    )
}

@Composable
fun DialogSection(text: String) {
    PText(text, PhoneType.caption.copy(fontWeight = FontWeight.Medium), OreachTheme.colors.onSurface2,
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 6.dp))
}

@Composable
fun DialogRow(key: String, value: String, modifier: Modifier = Modifier, mono: Boolean = false,
    description: String? = null, flexibleKey: Boolean = false, end: (@Composable RowScope.() -> Unit)? = null) {
    val c = OreachTheme.colors
    Row(
        modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = if (description == null && !mono) Alignment.CenterVertically else Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PText(key, PhoneType.label, c.onSurface2, if (flexibleKey) Modifier.weight(1f) else Modifier.width(72.dp))
        val style = if (mono) PhoneType.mono else PhoneType.body
        if (description == null) {
            PText(value, style, modifier = if (flexibleKey) Modifier else Modifier.weight(1f))
        } else {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                PText(value, style)
                PText(description, PhoneType.caption.copy(lineHeight = 19.375.sp), c.onSurface2)
            }
        }
        if (end != null) end()
    }
}

@Composable
fun ColumnScope.DialogBody(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()), content = content)
}

@Composable
fun DialogButtons(top: Dp = 16.dp, content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = top),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
fun DialogLink(text: String, color: Color? = null, compact: Boolean = false, onClick: () -> Unit) {
    Pressable(Modifier, onClick = onClick) {
        Box(Modifier.padding(horizontal = 6.dp, vertical = if (compact) 0.dp else 4.dp)) {
            val type = if (compact) PhoneType.body.copy(fontSize = 14.sp, lineHeight = 18.sp) else PhoneType.body
            PText(text, type, color ?: OreachTheme.colors.primary)
        }
    }
}

@Composable
fun DialogSteps(current: Int) {
    Row(Modifier.fillMaxWidth().padding(bottom = 14.dp), horizontalArrangement = Arrangement.Center) {
        repeat(3) { index ->
            val active = index + 1 == current
            val width by animateFloatAsState(if (active) 30f else 18f, tween(180), label = "step")
            Box(
                Modifier.width(width.dp).height(4.dp).clip(RoundedCornerShape(2.dp))
                    .background(if (active) OreachTheme.colors.primary else OreachTheme.colors.surface3),
            )
            if (index < 2) Spacer(Modifier.width(6.dp))
        }
    }
}

@Composable
fun FingerprintBox(groups: List<String>) {
    val rows = groups.chunked(4)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 2.dp, bottom = 10.dp)
            .clip(RoundedCornerShape(16.dp)).background(OreachTheme.colors.let { if (it.isDark) it.surface3 else it.surface2 })
            .padding(horizontal = 12.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        rows.forEach { row ->
            Row(Modifier.heightIn(min = 26.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                row.forEach { group ->
                    PText(group, PhoneType.monoLarge, modifier = Modifier.padding(horizontal = 7.dp), maxLines = 1)
                }
            }
        }
    }
}

@Composable
fun NoticeBox(text: String, warn: Boolean = false, modifier: Modifier = Modifier) {
    val c = OreachTheme.colors
    Box(
        modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(if (warn) c.poor.copy(alpha = 0.12f) else if (c.isDark) c.surface3 else c.surface2)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        PText(text, PhoneType.caption.copy(fontSize = 13.sp, lineHeight = 20.8.sp), if (warn) c.poor else c.onSurface2)
    }
}

@Composable
fun Spinner(color: Color, size: Dp = 22.dp) {
    val transition = rememberInfiniteTransition(label = "spin")
    val angle by transition.animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "angle")
    Canvas(Modifier.size(size)) {
        rotate(angle) {
            drawArc(color, 0f, 280f, false, style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round))
        }
    }
}

@Composable
fun WaitingBox(text: String, color: Color? = null, sub: String? = null, refreshMark: Boolean = false) {
    val c = OreachTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 4.dp, bottom = 6.dp)
            .clip(RoundedCornerShape(18.dp)).background(if (c.isDark) c.surface3 else c.surface2)
            .padding(horizontal = 16.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (refreshMark) PrototypeRefreshMark(color ?: c.primary)
        else Spinner(color ?: c.primary)
        Column(Modifier.weight(1f)) {
            PText(text, PhoneType.bodyTight.copy(lineHeight = 22.4.sp), c.onSurface)
            if (sub != null) {
                Spacer(Modifier.height(2.dp))
                PText(sub, PhoneType.caption, c.onSurface2)
            }
        }
    }
}

/* ------------------------------------------------------------------ */
/* 线路卡背景、缩略图、头像                                             */
/* ------------------------------------------------------------------ */

@Composable
fun ConstructivistBackground(kind: SourceKind, modifier: Modifier = Modifier, animateBackground: Boolean = true) {
    val source = when (kind) {
        SourceKind.Official -> "official"
        SourceKind.Server -> "server"
        SourceKind.Tailscale -> "ts"
        else -> "none"
    }
    PrototypeRouteBackground(source, modifier, animateBackground = animateBackground)
}

@Composable
fun Sparkline(values: List<Int>, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        if (values.size < 2) return@Canvas
        val max = (values.maxOrNull() ?: 1) * 1.12f
        val min = (values.minOrNull() ?: 0) * 0.88f
        val span = (max - min).takeIf { it > 0.1f } ?: 1f
        val path = Path()
        values.forEachIndexed { index, value ->
            val x = index.toFloat() / (values.size - 1) * size.width
            val y = size.height - 6f - ((value - min) / span) * (size.height - 20f)
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val fill = Path().apply {
            addPath(path)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }
        drawPath(fill, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.42f), Color.Transparent)))
        drawPath(path, Color.White, style = Stroke(width = 1.6f))
    }
}

@Composable
fun DesktopThumb(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRect(
            Brush.radialGradient(
                colors = listOf(Color(0xFFFF9A4D), Color(0xFFC2386A), Color(0xFF2A1240)),
                center = Offset(w * 0.72f, h * 0.28f),
                radius = w * 1.1f,
            ),
        )
        drawRoundRect(Color(0xFFF5F6FA).copy(alpha = 0.94f), Offset(w * 0.10f, h * 0.14f), Size(w * 0.48f, h * 0.50f), CornerRadius(3f))
        drawRect(Color(0xFF3482FF), Offset(w * 0.10f, h * 0.14f), Size(w * 0.48f, h * 0.08f))
        drawRoundRect(Color(0xFF1C1C20).copy(alpha = 0.94f), Offset(w * 0.46f, h * 0.32f), Size(w * 0.42f, h * 0.40f), CornerRadius(3f))
        drawRect(Color(0xFF5EF29B), Offset(w * 0.50f, h * 0.40f), Size(w * 0.24f, h * 0.03f))
        drawRect(Color.White.copy(alpha = 0.5f), Offset(w * 0.50f, h * 0.47f), Size(w * 0.30f, h * 0.02f))
        drawRect(Color.White.copy(alpha = 0.35f), Offset(w * 0.50f, h * 0.53f), Size(w * 0.26f, h * 0.02f))
        drawRect(Color(0xCC101018), Offset(0f, h * 0.87f), Size(w, h * 0.13f))
        repeat(4) { index ->
            drawRoundRect(Color.White.copy(alpha = 0.75f), Offset(w * (0.38f + index * 0.07f), h * 0.925f), Size(6f, 6f), CornerRadius(2f))
        }
    }
}

@Composable
fun LandscapeThumb(modifier: Modifier = Modifier, positionY: Float = PrototypeCrop.thumbnail) {
    PrototypeArtwork(portrait = false, modifier = modifier, positionY = positionY)
}

@Composable
fun PortraitThumb(modifier: Modifier = Modifier, positionY: Float = PrototypeCrop.thumbnail) {
    PrototypeArtwork(portrait = true, modifier = modifier, positionY = positionY)
}

@Composable
fun DeviceThumb(device: PhoneDevice, modifier: Modifier = Modifier, positionY: Float = PrototypeCrop.thumbnail, dim: Boolean = false) {
    Box(modifier.clip(RoundedCornerShape(0.dp))) {
        when {
            device.os == DeviceOs.Unknown -> Box(Modifier.fillMaxSize().background(OreachTheme.colors.surface3),
                contentAlignment = Alignment.Center) {
                PhoneIcon("devices", 32.dp, OreachTheme.colors.onSurface2)
            }
            device.shot -> DesktopThumb(Modifier.fillMaxSize())
            else -> PrototypeArtwork(device.os == DeviceOs.Android, Modifier.fillMaxSize(), positionY, dim)
        }
        if (dim && device.shot) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.30f)))
    }
}

@Composable
fun CatAvatar(size: Dp, ringColor: Color?) {
    PrototypeAvatar(size, ring = ringColor, empty = ringColor == null)
}

@Composable
fun ChevronRight(size: Dp = 18.dp, tint: Color? = null) {
    PhoneIcon("chev-r", size, tint ?: OreachTheme.colors.onSurface3, 2f)
}
