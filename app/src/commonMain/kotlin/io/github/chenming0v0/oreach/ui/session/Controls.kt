// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import io.github.chenming0v0.oreach.ui.theme.PrototypeModal
import io.github.chenming0v0.oreach.ui.theme.ReportPrototypeModalTitle
import io.github.chenming0v0.oreach.ui.theme.rememberPrototypeIndicator
import io.github.chenming0v0.oreach.ui.theme.buttonShape
import io.github.chenming0v0.oreach.ui.theme.dialogShape

/** 原型 components.css 的 SuperSwitch：50×30 轨道，22 的白色滑块。 */
@Composable
fun OreachSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    trackOn: Color = OreachTheme.colors.primary,
    trackOff: Color = Color.White.copy(alpha = 0.2f),
) {
    val offset by animateFloatAsState(
        targetValue = if (checked) 20f else 0f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 520f),
        label = "switch-offset",
    )
    val track by animateColorAsState(
        targetValue = if (checked) trackOn else trackOff,
        animationSpec = spring(stiffness = 900f),
        label = "switch-track",
    )
    Box(
        modifier = modifier
            .size(50.dp, 30.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
            .clip(RoundedCornerShape(15.dp))
            .background(track)
            .toggleable(value = checked, interactionSource = null, indication = null, enabled = enabled,
                role = Role.Switch, onValueChange = onCheckedChange),
    ) {
        Box(
            modifier = Modifier
                .padding(start = 4.dp, top = 4.dp)
                .graphicsLayer { translationX = offset.dp.toPx() }
                .size(22.dp)
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

/** 自定义滑块：画质码率、音量、键位透明度都用它，不依赖 material3。 */
@Composable
fun OreachSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..100f,
    enabled: Boolean = true,
    activeColor: Color = OreachTheme.colors.primary,
    trackColor: Color = Color.White.copy(alpha = 0.18f),
    onValueChangeFinished: ((Boolean) -> Unit)? = null,
    label: String? = null,
    valueLabel: String? = null,
    adjustWithKey: ((Int) -> Float)? = null,
) {
    val latestChange = androidx.compose.runtime.rememberUpdatedState(onValueChange)
    val latestFinish = androidx.compose.runtime.rememberUpdatedState(onValueChangeFinished)
    var widthPx by remember { mutableStateOf(1f) }
    val current = value.coerceIn(valueRange)
    val increment = (valueRange.endInclusive - valueRange.start) * .05f
    val fraction = ((value - valueRange.start) / (valueRange.endInclusive - valueRange.start)).coerceIn(0f, 1f)
    val thumbFraction by animateFloatAsState(fraction, spring(stiffness = 1200f), label = "slider-thumb")
    fun commit(requested: Float): Boolean {
        val next = requested.coerceIn(valueRange)
        if (!enabled || next == current) return false
        latestChange.value(next)
        latestFinish.value?.invoke(true)
        return true
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(28.dp)
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .semantics {
                if (label != null) contentDescription = label
                if (valueLabel != null) stateDescription = valueLabel
                progressBarRangeInfo = ProgressBarRangeInfo(current, valueRange)
                if (enabled) setProgress { commit(it) } else disabled()
            }
            .onKeyEvent { event ->
                if (!enabled || event.type != KeyEventType.KeyDown) return@onKeyEvent false
                val direction = when (event.key) {
                    Key.DirectionUp, Key.DirectionRight -> 1
                    Key.DirectionDown, Key.DirectionLeft -> -1
                    else -> return@onKeyEvent false
                }
                commit(adjustWithKey?.invoke(direction) ?: current + increment * direction)
                true
            }
            .focusable(enabled)
            .pointerInput(enabled, valueRange) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    fun emit(x: Float) {
                        val f = (x / widthPx).coerceIn(0f, 1f)
                        latestChange.value(valueRange.start + f * (valueRange.endInclusive - valueRange.start))
                    }
                    val down = awaitFirstDown()
                    var finished = false
                    try {
                        emit(down.position.x)
                        down.consume()
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed) break
                            if (!change.pressed) {
                                if (latestFinish.value != null) emit(change.position.x)
                                finished = true
                                change.consume()
                                break
                            }
                            emit(change.position.x)
                            change.consume()
                        }
                    } finally {
                        latestFinish.value?.invoke(finished)
                    }
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(trackColor),
        )
        Box(
            Modifier
                .fillMaxWidth(thumbFraction)
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(if (enabled) activeColor else activeColor.copy(alpha = 0.4f)),
        )
        Box(
            Modifier
                .graphicsLayer { translationX = thumbFraction * (widthPx - 16.dp.toPx()) }
                .size(16.dp)
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

data class SegmentOption(val label: String, val sub: String? = null, val enabled: Boolean = true)

@Composable
fun OreachSegmented(
    options: List<SegmentOption>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    mini: Boolean = false,
    tall: Boolean = false,
    onTrack: Color = OreachTheme.colors.primary,
    enabled: Boolean = true,
    trackColor: Color = Color.Black.copy(alpha = 0.3f),
    itemHeight: Dp? = null,
    indicatorMotion: FiniteAnimationSpec<Float>? = null,
) {
    val indicator = rememberPrototypeIndicator()
    val height = itemHeight ?: if (mini) 28.dp else if (tall) 44.dp else 34.dp
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(if (mini) 11.dp else 14.dp))
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .background(trackColor)
            .padding(3.dp),
    ) {
        indicator.Track(selectedIndex, onTrack, height, corner = if (mini) 9.dp else 11.dp, motion = indicatorMotion)
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        options.forEachIndexed { index, option ->
            val selected = index == selectedIndex
            val selectable = enabled && option.enabled
            Box(
                modifier = indicator.anchor(index)
                    .weight(1f)
                    .height(height)
                    .graphicsLayer { alpha = if (option.enabled) 1f else 0.45f }
                    .selectable(selected, interactionSource = null, indication = null, enabled = selectable) { onSelect(index) },
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    BasicText(
                        option.label,
                        style = TextStyle(fontFamily = OreachTheme.type.fontFamily,
                            fontSize = if (mini) 12.sp else 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) Color.White else Color.White.copy(alpha = 0.8f),
                            textAlign = TextAlign.Center,
                        ),
                    )
                    option.sub?.let {
                        BasicText(
                            it,
                            style = TextStyle(fontFamily = OreachTheme.type.fontFamily,
                                fontSize = 10.5.sp,
                                color = Color.White.copy(alpha = 0.68f),
                            ),
                        )
                    }
                }
            }
        }
        }
    }
}

/** 单选行：选中的整行变蓝并打勾。 */
@Composable
fun OreachChoiceRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg by animateColorAsState(
        if (selected) OreachTheme.colors.primary else Color.Transparent,
        spring(stiffness = 800f),
        label = "choice-bg",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(50.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .selectable(selected, interactionSource = remember { MutableInteractionSource() }, indication = null,
                role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            label,
            modifier = Modifier.weight(1f),
            style = TextStyle(fontFamily = OreachTheme.type.fontFamily,
                fontSize = 14.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = Color.White,
            ),
        )
        if (selected) Glyph("check", 20.dp, Color.White, 2.6f)
    }
}

/** 弹层里的复选行：左侧勾选位固定 16，右侧文字。 */
@Composable
fun OreachCheckRow(
    label: String,
    checked: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(9.dp))
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown().consume()
                    var pressed = true
                    while (pressed) {
                        val change = awaitPointerEvent().changes.firstOrNull() ?: break
                        pressed = change.pressed
                        if (!pressed) onClick()
                        change.consume()
                    }
                }
            }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(16.dp), contentAlignment = Alignment.CenterStart) {
            if (checked) Glyph("check", 16.dp, OreachTheme.colors.primary, 2.2f)
        }
        BasicText(
            label,
            style = TextStyle(fontFamily = OreachTheme.type.fontFamily,
                fontSize = 14.sp,
                color = if (enabled) OreachTheme.colors.onSurface else OreachTheme.colors.onSurface3,
            ),
        )
    }
}

/** 来源小方块：官方 / 自有 / TS 共用服务器图标，只换底色。 */
@Composable
fun SourceSquare(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 30.dp,
    iconSize: Dp = 15.dp,
    icon: String = "srv",
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(when { size == 26.dp -> 8.dp; size > 24.dp -> 9.dp; else -> 7.dp }))
            .background(color),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(icon, iconSize, Color.White, 2.2f)
    }
}

/** 通用确认框，替换原型 MF.confirm。 */
@Composable
fun OreachConfirmDialog(
    title: String,
    description: String,
    okLabel: String,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    danger: Boolean = true,
) {
    val colors = OreachTheme.colors
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
            ) {},
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .width(360.dp)
                .clip(dialogShape())
                .background(colors.dialog)
                .padding(horizontal = 24.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BasicText(
                title,
                style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface),
            )
            Spacer(Modifier.height(8.dp))
            BasicText(
                description,
                style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.5.sp, lineHeight = 21.sp, color = colors.onSurface2, textAlign = TextAlign.Center),
            )
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DialogButton("取消", false, onCancel)
                DialogButton(okLabel, true, onConfirm, danger)
            }
        }
    }
}

@Composable
private fun DialogButton(
    label: String,
    primary: Boolean,
    onClick: () -> Unit,
    danger: Boolean = false,
) {
    val colors = OreachTheme.colors
    val background = when {
        danger -> colors.poor.copy(alpha = 0.14f)
        primary -> colors.primary
        else -> colors.surface3
    }
    val textColor = when {
        danger -> colors.poor
        primary -> colors.onPrimary
        else -> colors.onSurface
    }
    SinkBox(
        onClick = onClick,
        modifier = Modifier
            .width(140.dp)
            .height(48.dp),
        shape = buttonShape(),
        color = background,
        pressedScale = 0.97f,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            BasicText(label, style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = textColor))
        }
    }
}

/** 远控里的短暂提示：发出去的按键回显、操作结果。 */
@Composable
internal fun RemoteExitSheet(state: RemoteSessionState, onExit: () -> Unit) {
    val colors = OreachTheme.colors
    val dismiss = { state.exitConfirmOpen = false }
    PrototypeModal(visible = state.exitConfirmOpen, onDismiss = dismiss) {
        ReportPrototypeModalTitle("退出远控？")
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            BasicText("退出远控？", style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface))
            Spacer(Modifier.height(8.dp))
            BasicText("将断开与 ${state.info.name} 的连接",
                style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.5.sp, color = colors.onSurface2, textAlign = TextAlign.Center))
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DialogButton("取消", false, dismiss)
                DialogButton("退出", true, { if (state.exitConfirmOpen) { dismiss(); onExit() } }, danger = true)
            }
        }
    }
}

@Composable
fun OreachToast(text: String, modifier: Modifier = Modifier, bottom: Dp = 100.dp) {
    if (text.isEmpty()) return
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 24.dp, bottom = bottom),
        contentAlignment = Alignment.BottomCenter,
    ) {
        BasicText(
            text,
            modifier = Modifier
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xF0242424))
                .padding(horizontal = 18.dp, vertical = 11.dp),
            style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 14.sp, lineHeight = 20.sp, color = Color.White, textAlign = TextAlign.Center),
        )
    }
}

@Composable
fun OreachDivider(modifier: Modifier = Modifier, color: Color = Color.White.copy(alpha = 0.06f)) {
    Box(modifier.fillMaxWidth().height(1.dp).background(color))
}

@Composable
fun OreachIconButton(
    icon: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 34.dp,
    tint: Color = OreachTheme.colors.onSurface2,
    stroke: Float = 1.8f,
) {
    SinkBox(
        onClick = onClick,
        modifier = modifier.size(size),
        shape = RoundedCornerShape(size / 2),
        color = Color.Transparent,
        pressedScale = 0.86f,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Glyph(icon, size * 0.55f, tint, stroke)
        }
    }
}

@Composable
fun BasicLabel(
    text: String,
    color: Color = OreachTheme.colors.onSurface,
    size: Int = 14,
    weight: FontWeight = FontWeight.Normal,
    modifier: Modifier = Modifier,
) {
    BasicText(
        text,
        modifier = modifier,
        style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = size.sp, fontWeight = weight, color = color),
    )
}

@Composable
fun HSpacer(width: Dp) = Spacer(Modifier.width(width))

@Composable
fun VSpacer(height: Dp) = Spacer(Modifier.height(height))

/** 给暗色面板用的描边按钮。 */
@Composable
fun OutlinePill(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Color.White,
    background: Color = Color.White.copy(alpha = 0.08f),
) {
    SinkBox(
        onClick = onClick,
        modifier = modifier.heightIn(min = 32.dp),
        shape = RoundedCornerShape(16.dp),
        color = background,
        pressedScale = 0.94f,
    ) {
        Box(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
            BasicText(text, style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = tint))
        }
    }
}

@Composable
fun CircleIcon(
    icon: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    background: Color = Color.White.copy(alpha = 0.14f),
    tint: Color = Color.White,
    size: Dp = 46.dp,
    iconSize: Dp = 20.dp,
) {
    SinkBox(
        onClick = onClick,
        modifier = modifier.size(size),
        shape = CircleShape,
        color = background,
        pressedScale = 0.92f,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Glyph(icon, iconSize, tint, 2f)
        }
    }
}

/** 竖向滚动条隐藏的滚动容器由调用方用 verticalScroll 实现；这里提供一致的间距。 */
@Composable
fun PanelCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.08f)),
    ) { content() }
}

@Composable
fun RemoteSectionTitle(text: String, modifier: Modifier = Modifier) {
    BasicText(
        text,
        modifier = modifier.padding(start = 6.dp, top = 14.dp, bottom = 8.dp),
        style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.5.sp, color = Color.White.copy(alpha = 0.55f)),
    )
}

/** 圆角框里的值行，例如分辨率、缩放。 */
@Composable
fun RemoteValueRow(
    icon: String?,
    label: String,
    value: String? = null,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    chevron: Boolean = onClick != null,
    description: String? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .then(
                if (onClick != null) Modifier.clickable(remember { MutableInteractionSource() }, null,
                    enabled = enabled, role = Role.Button, onClick = onClick) else Modifier,
            )
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) {
            Glyph(icon, 20.dp, if (enabled) Color.White else Color.White.copy(alpha = 0.6f), 1.7f)
        }
        Column(Modifier.weight(1f)) {
            BasicText(
                label,
                style = TextStyle(fontFamily = OreachTheme.type.fontFamily,
                    fontSize = 14.sp,
                    lineHeight = 18.2.sp,
                    color = if (enabled) Color.White else Color.White.copy(alpha = 0.6f),
                ),
            )
            description?.let {
                BasicText(it, Modifier.padding(top = 2.dp), style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 11.5.sp, lineHeight = 17.25.sp, color = Color.White.copy(alpha = 0.55f)))
            }
        }
        value?.let {
            BasicText(
                it,
                style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.5.sp, color = Color.White.copy(alpha = 0.55f)),
                modifier = Modifier.widthIn(max = 136.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (chevron) {
            Glyph("chev-r", 16.dp, Color.White.copy(alpha = 0.4f), 2f)
        }
    }
}
