// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.keymap

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.theme.LocalPrototypeMotion
import io.github.chenming0v0.oreach.ui.theme.OreachMotion
import io.github.chenming0v0.oreach.ui.session.Glyph
import io.github.chenming0v0.oreach.ui.session.OreachConfirmDialog
import io.github.chenming0v0.oreach.ui.session.OreachDivider
import io.github.chenming0v0.oreach.ui.session.OreachSegmented
import io.github.chenming0v0.oreach.ui.session.OreachSlider
import io.github.chenming0v0.oreach.ui.session.OreachSwitch
import io.github.chenming0v0.oreach.ui.session.PanelCard
import io.github.chenming0v0.oreach.ui.session.RemotePalette
import io.github.chenming0v0.oreach.ui.session.RemoteSectionTitle
import io.github.chenming0v0.oreach.ui.session.SegmentOption
import io.github.chenming0v0.oreach.ui.session.SinkBox
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** 「操作」面板里的按键映射几行：启用开关、编辑、其他设置。 */
@Composable
fun KeymapPanelRows(
    state: KeymapState,
    onEdit: () -> Unit,
    onSettings: () -> Unit,
    onToggle: () -> Unit = state::toggle,
) {
    Column {
        KeymapActionRow(
            icon = "keymap",
            label = "启用按键映射",
            sub = if (state.on) "${state.name} · ${state.keys.size} 个键位" else null,
        ) {
            OreachSwitch(
                checked = state.on,
                onCheckedChange = { onToggle() },
                modifier = Modifier.semantics { contentDescription = "启用按键映射" },
            )
        }
        if (state.on) {
            OreachDivider()
            KeymapActionRow(icon = "pencil", label = "编辑键位", onClick = onEdit)
            OreachDivider()
            KeymapActionRow(icon = "sliders", label = "其他设置", onClick = onSettings)
        }
    }
}

@Composable
private fun KeymapActionRow(
    icon: String,
    label: String,
    sub: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(icon, 20.dp, Color.White, 1.7f)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            BasicText(label, style = TextStyle(fontSize = 14.sp, color = Color.White))
            sub?.let {
                BasicText(
                    it,
                    style = TextStyle(fontSize = 11.5.sp, color = Color.White.copy(alpha = 0.55f)),
                )
            }
        }
        if (trailing != null) {
            trailing()
        } else if (onClick != null) {
            Glyph("chev-r", 16.dp, Color.White.copy(alpha = 0.4f), 2f)
        }
    }
}

/** 编辑条 / 加键页 / 视角控制页。放在远控画面最上层。 */
@Composable
fun KeymapEditOverlay(
    state: KeymapState,
    onToast: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!state.edit) return
    Box(modifier.fillMaxSize()) {
        when (state.pick) {
            KeymapPick.VIEW_3D -> Keymap3DPage(
                state = state,
                onBack = { state.enterPick(null) },
            )
            KeymapPick.SINGLE, KeymapPick.COMBO -> KeymapPickPage(
                state = state,
                onToast = onToast,
            )
            null -> KeymapEditBar(state = state, onToast = onToast)
        }
        if (state.saving) Box(Modifier.fillMaxSize().background(Color(0x88000000)).clickable { }, contentAlignment = Alignment.Center) {
            BasicText("正在保存键位…", style = TextStyle(color = Color.White))
        }
    }
}

@Composable
private fun KeymapEditBar(
    state: KeymapState,
    onToast: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var confirmClear by remember { mutableStateOf(false) }
    val reduced = LocalPrototypeMotion.current.reduced
    val slideDuration = if (reduced) 0 else 500
    val fadeDuration = if (reduced) 0 else 300
    val entry = remember(reduced) { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(entry) { if (!reduced) entry.animateTo(1f, tween(550, easing = OreachMotion.spring)) }
    val tabTop by animateDpAsState(if (state.barUp) 0.dp else 56.dp, tween(slideDuration, easing = OreachMotion.spring), label = "keymap-bar-handle")
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(visible = !state.barUp, modifier = Modifier.align(Alignment.TopCenter),
            enter = slideInVertically(tween(slideDuration, easing = OreachMotion.spring)) { (-1.2f * it).roundToInt() } + fadeIn(tween(fadeDuration)),
            exit = slideOutVertically(tween(slideDuration, easing = OreachMotion.spring)) { (-1.2f * it).roundToInt() } + fadeOut(tween(fadeDuration))) {
            val acceptsInput = !state.barUp
            Row(
                modifier = Modifier
                    .padding(top = 10.dp)
                    .graphicsLayer {
                        translationY = (-24).dp.toPx() * (1f - entry.value)
                        scaleX = .96f + .04f * entry.value
                        scaleY = scaleX
                        alpha = entry.value.coerceIn(0f, 1f)
                    }
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xDB1E1E22))
                    .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(16.dp))
                    .padding(6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SinkBox(
                    onClick = if (acceptsInput) ({ onToast("方案重命名暂未开放") }) else null,
                    modifier = Modifier.height(32.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = Color.Transparent,
                ) {
                    Row(
                        Modifier.fillMaxHeight().padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        BasicText(
                            state.name,
                            style = TextStyle(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White),
                        )
                        Glyph("pencil", 14.dp, Color.White, 2f)
                    }
                }
                BarSeparator()
                KeymapBarTool("单个按键", "plus", acceptsInput) { state.enterPick(KeymapPick.SINGLE) }
                KeymapBarTool("组合键", "plus", acceptsInput) { state.enterPick(KeymapPick.COMBO) }
                KeymapBarTool("3D 视角控制", "cube", acceptsInput) { state.enterPick(KeymapPick.VIEW_3D) }
                BarSeparator()
                KeymapBarTool("清空", acceptsInput = acceptsInput) { confirmClear = true }
                KeymapBarTool("取消", acceptsInput = acceptsInput) {
                    state.cancelEdit()
                    onToast("已放弃这次修改")
                }
                SinkBox(
                    onClick = if (acceptsInput) ({
                        scope.launch {
                            if (state.saveEdit()) onToast("键位已保存到「${state.name}」")
                            else onToast(state.saveError ?: "正在保存")
                        }
                    }) else null,
                    modifier = Modifier.height(32.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = RemotePalette.blue,
                ) {
                    Box(Modifier.fillMaxHeight().padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                        BasicText(
                            "保存",
                            style = TextStyle(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White),
                        )
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = tabTop)
                .size(44.dp, 22.dp)
                .semantics { contentDescription = if (state.barUp) "展开编辑工具栏" else "收起编辑工具栏" }
                .clip(RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp))
                .background(Color(0xC71E1E22))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { state.barUp = !state.barUp },
            contentAlignment = Alignment.Center,
        ) {
            Glyph(if (state.barUp) "chev-d" else "chev-u", 16.dp, Color.White, 2.4f)
        }

        if (state.selectedId == null) {
            BasicText(
                "拖动键位调整位置，点一下选中后可以删除",
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 30.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                style = TextStyle(fontSize = 12.sp, color = Color.White.copy(alpha = 0.85f)),
            )
        }
    }
    if (confirmClear) {
        OreachConfirmDialog(
            title = "清空所有键位？",
            description = "只清空正在编辑的方案，点「取消」可以恢复",
            okLabel = "清空",
            onCancel = { confirmClear = false },
            onConfirm = {
                confirmClear = false
                state.clearKeys()
            },
        )
    }
}

@Composable
private fun KeymapBarTool(label: String, icon: String? = null, acceptsInput: Boolean, onClick: () -> Unit) {
    SinkBox(
        onClick = onClick.takeIf { acceptsInput },
        modifier = Modifier.height(32.dp),
        shape = RoundedCornerShape(10.dp),
        color = Color.White.copy(alpha = 0.08f),
    ) {
        Row(
            Modifier.fillMaxHeight().padding(horizontal = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (icon != null) Glyph(icon, 15.dp, Color.White, 2.2f)
            BasicText(label, style = TextStyle(fontSize = 12.5.sp, color = Color.White))
        }
    }
}

@Composable
private fun BarSeparator() {
    Box(Modifier.size(1.dp, 18.dp).background(Color.White.copy(alpha = 0.14f)))
}

/** 操作 → 按键映射 → 其他设置。 */
@Composable
fun KeymapSettingsPage(
    state: KeymapState,
    modifier: Modifier = Modifier,
    surfaceOptionsAvailable: Boolean = false,
    hapticsAvailable: Boolean = false,
) {
    Box(modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 18.dp),
        ) {
            RemoteSectionTitle("基础设置")
            PanelCard {
                Column {
                    SliderRow("键位透明度", state.alpha.toFloat(), 20f..100f) { state.alpha = it.toInt() }
                    OreachDivider()
                    SliderRow("按键放大", state.scale.toFloat(), 0f..100f) { state.scale = it.toInt() }
                    OreachDivider()
                    SliderRow("镜头灵敏度", state.sensitivity.toFloat(), 0f..100f) { state.sensitivity = it.toInt() }
                    OreachDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth().height(50.dp).padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(if (surfaceOptionsAvailable) "双指缩放" else "双指缩放 · 当前不可用", modifier = Modifier.weight(1f), style = TextStyle(fontSize = 14.sp, color = Color.White))
                        OreachSwitch(checked = state.pinchZoom, onCheckedChange = { state.pinchZoom = it }, enabled = surfaceOptionsAvailable && !state.saving)
                    }
                }
            }
            RemoteSectionTitle("操作反馈")
            PanelCard {
                Row(
                    modifier = Modifier.fillMaxWidth().height(50.dp).padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicText(if (hapticsAvailable) "点击按键时震动" else "按键震动 · 当前不可用", modifier = Modifier.weight(1f), style = TextStyle(fontSize = 14.sp, color = Color.White))
                    OreachSwitch(checked = state.vibrate, onCheckedChange = { state.vibrate = it }, enabled = hapticsAvailable && !state.saving)
                }
            }
        }
    }
}

@Composable
private fun SliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean = true,
    onChange: (Float) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().height(50.dp).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(label, modifier = Modifier.weight(1f), style = TextStyle(fontSize = 14.sp, color = Color.White))
        OreachSlider(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.width(118.dp),
            valueRange = range,
            enabled = enabled,
            label = label,
        )
    }
}

@Composable
private fun Keymap3DPage(
    state: KeymapState,
    onBack: () -> Unit,
) {
    val v = state.v3d
    Box(Modifier.fillMaxSize().background(RemotePalette.page)) {
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .background(RemotePalette.pageHead)
                    .padding(horizontal = 30.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SinkBox(
                    onClick = onBack,
                    modifier = Modifier.size(32.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = Color.Transparent,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Glyph("chev-l", 22.dp, Color.White, 2f)
                    }
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    BasicText(
                        "视角控制",
                        style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White.copy(alpha = 0.86f)),
                    )
                }
                Spacer(Modifier.width(32.dp))
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 40.dp, vertical = 12.dp),
            ) {
                PanelCard {
                    Row(
                        modifier = Modifier.fillMaxWidth().height(50.dp).padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Glyph("cube", 20.dp, Color.White, 1.7f)
                        Spacer(Modifier.width(12.dp))
                        BasicText("开启 3D 视角控制", modifier = Modifier.weight(1f), style = TextStyle(fontSize = 14.sp, color = Color.White))
                        OreachSwitch(checked = v.on, onCheckedChange = { state.set3d { d -> d.copy(on = it) } })
                    }
                }
                RemoteSectionTitle("基础设置")
                PanelCard {
                    Column(
                        modifier = Modifier.graphicsLayer { alpha = if (v.on) 1f else 0.5f },
                    ) {
                        Box(Modifier.padding(10.dp)) {
                            OreachSegmented(
                                options = listOf(
                                    SegmentOption("跟随鼠标移动", enabled = v.on),
                                    SegmentOption("左键按住拖拽", enabled = v.on),
                                    SegmentOption("右键按住拖拽", enabled = v.on),
                                    SegmentOption("中键按住拖拽", enabled = v.on),
                                ),
                                selectedIndex = listOf("follow", "left", "right", "mid").indexOf(v.mode).coerceAtLeast(0),
                                onSelect = { index ->
                                    if (v.on) {
                                        val mode = listOf("follow", "left", "right", "mid")[index]
                                        state.set3d { d -> d.copy(mode = mode) }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().height(50.dp).padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Glyph("pip", 20.dp, Color.White, 1.7f)
                            Spacer(Modifier.width(12.dp))
                            BasicText("控制区域", modifier = Modifier.weight(1f), style = TextStyle(fontSize = 14.sp, color = Color.White))
                            OreachSegmented(
                                options = listOf(SegmentOption("全屏", enabled = v.on), SegmentOption("右半屏", enabled = v.on)),
                                selectedIndex = if (v.area == "full") 0 else 1,
                                onSelect = { index ->
                                    state.set3d { d -> d.copy(area = if (index == 0) "full" else "right") }
                                },
                                modifier = Modifier.width(132.dp),
                                mini = true,
                            )
                        }
                        SliderRow("X 轴灵敏度", v.x.toFloat(), 0f..100f, enabled = v.on) {
                            state.set3d { d -> d.copy(x = it.toInt()) }
                        }
                        OreachDivider()
                        SliderRow("Y 轴灵敏度", v.y.toFloat(), 0f..100f, enabled = v.on) {
                            state.set3d { d -> d.copy(y = it.toInt()) }
                        }
                    }
                }
                RemoteSectionTitle("按键隐藏")
                PanelCard {
                    ToggleRow(
                        icon = "hide",
                        label = "自动隐藏虚拟按键",
                        desc = "游戏解锁鼠标时自动隐藏虚拟按键，回到触控 / 指针操作",
                        checked = v.autoHide,
                        onChange = { state.set3d { d -> d.copy(autoHide = it) } },
                    )
                }
                RemoteSectionTitle("其他设置")
                PanelCard {
                    ToggleRow(
                        icon = "mouse",
                        label = "禁用游戏画面点击",
                        desc = "游戏锁定鼠标时，只有虚拟按键能点，避免误触",
                        checked = v.noTap,
                        onChange = { state.set3d { d -> d.copy(noTap = it) } },
                    )
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }
}

@Composable
fun ToggleRow(
    label: String,
    desc: String? = null,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    icon: String? = null,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 50.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Glyph(icon, 20.dp, Color.White, 1.7f)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            BasicText(label, style = TextStyle(fontSize = 14.sp, color = Color.White.copy(alpha = if (enabled) 1f else 0.55f)))
            desc?.let {
                BasicText(it, style = TextStyle(fontSize = 11.5.sp, lineHeight = 17.sp, color = Color.White.copy(alpha = 0.55f)))
            }
        }
        OreachSwitch(checked = checked, onCheckedChange = onChange, enabled = enabled,
            modifier = Modifier.semantics { contentDescription = label })
    }
}

/** 给远控操作面板复用的键位统计。 */
fun KeymapState.summary(): String = "$name · ${keys.size} 个键位"
