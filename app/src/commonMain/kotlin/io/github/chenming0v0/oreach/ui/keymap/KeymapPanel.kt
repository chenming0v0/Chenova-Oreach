// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.keymap

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.session.Glyph
import io.github.chenming0v0.oreach.ui.session.OreachConfirmDialog
import io.github.chenming0v0.oreach.ui.session.OreachDivider
import io.github.chenming0v0.oreach.ui.session.OreachSegmented
import io.github.chenming0v0.oreach.ui.session.OreachSlider
import io.github.chenming0v0.oreach.ui.session.OreachSwitch
import io.github.chenming0v0.oreach.ui.session.PanelCard
import io.github.chenming0v0.oreach.ui.session.RemotePalette
import io.github.chenming0v0.oreach.ui.session.RemoteSectionTitle
import io.github.chenming0v0.oreach.ui.session.RemoteValueRow
import io.github.chenming0v0.oreach.ui.session.SegmentOption
import io.github.chenming0v0.oreach.ui.session.SinkBox

/** 「操作」面板里的按键映射几行：启用开关、编辑、其他设置。 */
@Composable
fun KeymapPanelRows(
    state: KeymapState,
    onEdit: () -> Unit,
    onSettings: () -> Unit,
) {
    Column {
        KeymapActionRow(
            icon = "keymap",
            label = "启用按键映射",
            sub = if (state.on) "${state.name} · ${state.keys.size} 个键位" else null,
        ) {
            OreachSwitch(
                checked = state.on,
                onCheckedChange = { state.toggle() },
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
    onEcho: (String) -> Unit,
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
            null -> KeymapEditBar(state = state, onEcho = onEcho, onToast = onToast)
        }
    }
}

@Composable
private fun KeymapEditBar(
    state: KeymapState,
    onEcho: (String) -> Unit,
    onToast: (String) -> Unit,
) {
    var confirmClear by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        if (!state.barUp) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 10.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xDB1E1E22))
                    .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(16.dp))
                    .padding(6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SinkBox(
                    onClick = { onToast("方案重命名") },
                    modifier = Modifier.height(32.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = Color.Transparent,
                ) {
                    Row(
                        Modifier.padding(horizontal = 8.dp),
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
                KeymapBarTool("单个按键", "plus") { state.enterPick(KeymapPick.SINGLE) }
                KeymapBarTool("组合键", "plus") { state.enterPick(KeymapPick.COMBO) }
                KeymapBarTool("3D 视角控制", "cube") { state.enterPick(KeymapPick.VIEW_3D) }
                BarSeparator()
                KeymapBarTool("清空") { confirmClear = true }
                KeymapBarTool("取消") {
                    state.cancelEdit()
                    onToast("已放弃这次修改")
                }
                SinkBox(
                    onClick = {
                        state.saveEdit()
                        onToast("键位已保存到「${state.name}」")
                    },
                    modifier = Modifier.height(32.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = RemotePalette.blue,
                ) {
                    Box(Modifier.padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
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
                .padding(top = if (state.barUp) 0.dp else 56.dp)
                .size(44.dp, 22.dp)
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
private fun KeymapBarTool(label: String, icon: String? = null, onClick: () -> Unit) {
    SinkBox(
        onClick = onClick,
        modifier = Modifier.height(32.dp),
        shape = RoundedCornerShape(10.dp),
        color = Color.White.copy(alpha = 0.08f),
    ) {
        Row(
            Modifier.padding(horizontal = 11.dp),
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

@Composable
private fun KeymapPickPage(
    state: KeymapState,
    onToast: (String) -> Unit,
) {
    val combo = state.pick == KeymapPick.COMBO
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
                    onClick = { state.enterPick(null) },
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
                        text = if (combo) {
                            buildAnnotatedString {
                                append("点击下方按键，")
                                withStyle(SpanStyle(color = RemotePalette.blue)) { append("添加 2~4 个按键") }
                                append("组成组合键")
                            }
                        } else {
                            buildAnnotatedString {
                                append("点击下方按键，")
                                withStyle(SpanStyle(color = RemotePalette.blue)) { append("添加对应按键") }
                                append("到画面")
                            }
                        },
                        style = TextStyle(fontSize = 14.sp, color = Color.White.copy(alpha = 0.86f)),
                    )
                }
                if (combo) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmallAction("清空") { state.combo = emptyList() }
                        SmallAction("保存", primary = true, enabled = state.combo.size >= 2) {
                            val added = state.addCombo()
                            if (added != null) onToast("已添加组合键「${added.label}」")
                        }
                    }
                } else {
                    Spacer(Modifier.width(32.dp))
                }
            }
            if (combo) ComboSlots(state)
            PickTabs(state = state, combo = combo)
            KeymapBoard(
                state = state,
                combo = combo,
                onToast = onToast,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SmallAction(
    label: String,
    primary: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    SinkBox(
        onClick = { if (enabled) onClick() },
        enabled = enabled,
        modifier = Modifier.height(30.dp),
        shape = RoundedCornerShape(10.dp),
        color = if (primary) RemotePalette.blue else Color.White.copy(alpha = 0.1f),
    ) {
        Box(
            Modifier
                .padding(horizontal = 16.dp)
                .graphicsLayer { alpha = if (enabled) 1f else 0.35f },
            contentAlignment = Alignment.Center,
        ) {
            BasicText(label, style = TextStyle(fontSize = 13.sp, color = Color.White))
        }
    }
}

@Composable
private fun ComboSlots(state: KeymapState) {
    val count = (state.combo.size + 1).coerceIn(2, 4)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(58.dp)
            .background(Color(0xFF19191C)),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { index ->
            if (index > 0) {
                BasicText(
                    "+",
                    modifier = Modifier.padding(horizontal = 6.dp),
                    style = TextStyle(fontSize = 18.sp, color = Color.White.copy(alpha = 0.5f)),
                )
            }
            val filled = index < state.combo.size
            val next = index == state.combo.size
            Box(
                modifier = Modifier
                    .widthIn(min = 70.dp)
                    .height(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (filled) RemotePalette.blue else {
                            if (next) RemotePalette.blue.copy(alpha = 0.1f) else Color.White.copy(alpha = 0.08f)
                        },
                    )
                    .then(
                        if (next) {
                            Modifier.border(1.5.dp, RemotePalette.blue, RoundedCornerShape(10.dp))
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    if (filled) state.combo[index] else if (next) "请添加" else "",
                    style = TextStyle(
                        fontSize = 13.sp,
                        fontWeight = if (filled) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (filled) Color.White else Color.White.copy(alpha = 0.8f),
                    ),
                )
            }
        }
    }
}

@Composable
private fun PickTabs(state: KeymapState, combo: Boolean) {
    val tabs = if (combo) {
        listOf(KeymapTab.MAIN to "主键盘", KeymapTab.MOUSE to "鼠标按键")
    } else {
        listOf(KeymapTab.MAIN to "主键盘", KeymapTab.MOUSE to "鼠标按键与轮盘", KeymapTab.FN to "功能键")
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(36.dp)
            .background(Color(0xFF19191C))
            .padding(horizontal = 40.dp),
        horizontalArrangement = Arrangement.spacedBy(26.dp),
    ) {
        tabs.forEach { (tab, label) ->
            val on = state.tab == tab
            Box(
                modifier = Modifier
                    .height(36.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { state.switchTab(tab) },
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    label,
                    style = TextStyle(
                        fontSize = 13.sp,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (on) RemotePalette.blue else Color.White.copy(alpha = 0.62f),
                    ),
                )
                if (on) {
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(2.5.dp)
                            .background(RemotePalette.blue, RoundedCornerShape(2.dp)),
                    )
                }
            }
        }
    }
}

@Composable
private fun KeymapBoard(
    state: KeymapState,
    combo: Boolean,
    onToast: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    when (state.tab) {
        KeymapTab.MAIN -> FullKeyboardBoard(state = state, onToast = onToast, modifier = modifier)
        KeymapTab.MOUSE -> MouseBoard(state = state, combo = combo, onToast = onToast, modifier = modifier)
        KeymapTab.FN -> FnBoard(state = state, onToast = onToast, modifier = modifier)
    }
}

private data class KeyCapSpec(val label: String, val weight: Float, val send: String = label)

private val fullKeyboardRows: List<List<KeyCapSpec>> = listOf(
    listOf(
        KeyCapSpec("Esc", 1f),
        KeyCapSpec("", 0.75f),
        KeyCapSpec("F1", 1f), KeyCapSpec("F2", 1f), KeyCapSpec("F3", 1f), KeyCapSpec("F4", 1f),
        KeyCapSpec("", 0.75f),
        KeyCapSpec("F5", 1f), KeyCapSpec("F6", 1f), KeyCapSpec("F7", 1f), KeyCapSpec("F8", 1f),
        KeyCapSpec("", 0.5f),
        KeyCapSpec("F9", 1f), KeyCapSpec("F10", 1f), KeyCapSpec("F11", 1f), KeyCapSpec("F12", 1f),
    ),
    listOf(
        KeyCapSpec("`", 1f), KeyCapSpec("1", 1f), KeyCapSpec("2", 1f), KeyCapSpec("3", 1f),
        KeyCapSpec("4", 1f), KeyCapSpec("5", 1f), KeyCapSpec("6", 1f), KeyCapSpec("7", 1f),
        KeyCapSpec("8", 1f), KeyCapSpec("9", 1f), KeyCapSpec("0", 1f), KeyCapSpec("-", 1f),
        KeyCapSpec("=", 1f), KeyCapSpec("⌫", 2f, "Backspace"),
    ),
    listOf(
        KeyCapSpec("Tab", 1.5f),
        KeyCapSpec("Q", 1f), KeyCapSpec("W", 1f), KeyCapSpec("E", 1f), KeyCapSpec("R", 1f),
        KeyCapSpec("T", 1f), KeyCapSpec("Y", 1f), KeyCapSpec("U", 1f), KeyCapSpec("I", 1f),
        KeyCapSpec("O", 1f), KeyCapSpec("P", 1f), KeyCapSpec("[", 1f), KeyCapSpec("]", 1f),
        KeyCapSpec("\\", 1.5f),
    ),
    listOf(
        KeyCapSpec("Caps", 1.8f),
        KeyCapSpec("A", 1f), KeyCapSpec("S", 1f), KeyCapSpec("D", 1f), KeyCapSpec("F", 1f),
        KeyCapSpec("G", 1f), KeyCapSpec("H", 1f), KeyCapSpec("J", 1f), KeyCapSpec("K", 1f),
        KeyCapSpec("L", 1f), KeyCapSpec(";", 1f), KeyCapSpec("'", 1f),
        KeyCapSpec("Enter", 2.2f),
    ),
    listOf(
        KeyCapSpec("Shift", 2.3f),
        KeyCapSpec("Z", 1f), KeyCapSpec("X", 1f), KeyCapSpec("C", 1f), KeyCapSpec("V", 1f),
        KeyCapSpec("B", 1f), KeyCapSpec("N", 1f), KeyCapSpec("M", 1f), KeyCapSpec(",", 1f),
        KeyCapSpec(".", 1f), KeyCapSpec("/", 1f),
        KeyCapSpec("Shift", 2.7f),
    ),
    listOf(
        KeyCapSpec("Ctrl", 1.25f), KeyCapSpec("Win", 1.25f), KeyCapSpec("Alt", 1.25f),
        KeyCapSpec("Space", 6.25f),
        KeyCapSpec("Alt", 1.25f), KeyCapSpec("Win", 1.25f), KeyCapSpec("Menu", 1.25f), KeyCapSpec("Ctrl", 1.25f),
    ),
)

private val sideCtrlRows = listOf(
    listOf("PrtSc", "ScrLk", "Pause"),
    listOf("Ins", "Home", "PgUp"),
    listOf("Del", "End", "PgDn"),
    listOf("", "↑", ""),
    listOf("←", "↓", "→"),
)

private val sideNumRows = listOf(
    listOf("NumLk", "/", "*"),
    listOf("7", "8", "9"),
    listOf("4", "5", "6"),
    listOf("1", "2", "3"),
    listOf("0", ".", "Enter"),
)

@Composable
private fun FullKeyboardBoard(
    state: KeymapState,
    onToast: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxSize().padding(start = 30.dp, end = 30.dp, top = 8.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            fullKeyboardRows.forEach { row ->
                Row(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    row.forEach { spec ->
                        if (spec.label.isEmpty()) {
                            Spacer(Modifier.weight(spec.weight))
                        } else {
                            BoardKey(
                                label = spec.label,
                                modifier = Modifier.weight(spec.weight),
                                onClick = {
                                    if (state.pick == KeymapPick.COMBO) {
                                        addComboPart(state, spec.label, onToast)
                                    } else {
                                        state.addKey(KeymapKeyType.KEY, spec.send)
                                        onToast("已添加「${spec.send}」，拖到合适的位置")
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
        Column(
            modifier = Modifier.width(168.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            OreachSegmented(
                options = listOf(SegmentOption("控制键"), SegmentOption("数字键")),
                selectedIndex = if (state.side == KeymapSide.CTRL) 0 else 1,
                onSelect = { state.side = if (it == 0) KeymapSide.CTRL else KeymapSide.NUM },
                modifier = Modifier.fillMaxWidth(),
                mini = true,
            )
            val rows = if (state.side == KeymapSide.CTRL) sideCtrlRows else sideNumRows
            rows.forEach { row ->
                Row(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    row.forEach { label ->
                        if (label.isEmpty()) {
                            Spacer(Modifier.weight(1f))
                        } else {
                            BoardKey(
                                label = label,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    if (state.pick == KeymapPick.COMBO) {
                                        addComboPart(state, label, onToast)
                                    } else {
                                        state.addKey(KeymapKeyType.KEY, label)
                                        onToast("已添加「$label」，拖到合适的位置")
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BoardKey(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(
        if (pressed) RemotePalette.blue else Color(0xFF2A2A2E),
        spring(stiffness = 900f),
        label = "board-key",
    )
    val scale by animateFloatAsState(
        if (pressed) 0.9f else 1f,
        spring(dampingRatio = 0.45f, stiffness = 900f),
        label = "board-key-scale",
    )
    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(7.dp))
            .background(bg)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (label == "⌫") {
            Glyph("backspace", 16.dp, Color.White, 1.8f)
        } else {
            BasicText(label, style = TextStyle(fontSize = 11.5.sp, color = Color.White))
        }
    }
}

@Composable
private fun MouseBoard(
    state: KeymapState,
    combo: Boolean,
    onToast: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val items = if (combo) {
        listOf(
            Quad("mouse", "L", "鼠标左键"),
            Quad("mouse", "R", "鼠标右键"),
            Quad("mouse", "M", "鼠标中键"),
        )
    } else {
        listOf(
            Quad("mouse", "L", "鼠标左键"),
            Quad("mouse", "R", "鼠标右键"),
            Quad("mouse", "M", "鼠标中键"),
            Quad("wheel", "", "滚轮"),
            Quad("joy", "WASD", "方向轮盘 WASD"),
            Quad("joy", "↑↓←→", "方向轮盘 方向键"),
        )
    }
    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 30.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items.chunked(6).forEach { row ->
            Row(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                row.forEach { item ->
                    TileButton(
                        modifier = Modifier.weight(1f),
                        title = item.text,
                        onClick = {
                            if (combo) {
                                addComboPart(state, item.text.removePrefix("鼠标"), onToast)
                            } else {
                                val type = when (item.type) {
                                    "mouse" -> KeymapKeyType.MOUSE
                                    "wheel" -> KeymapKeyType.WHEEL
                                    else -> KeymapKeyType.JOY
                                }
                                state.addKey(type, item.key)
                                onToast("已添加「${item.text}」，拖到合适的位置")
                            }
                        },
                    ) {
                        when (item.type) {
                            "mouse" -> MouseGlyph(side = item.key, size = 26.dp, tint = Color.White)
                            "wheel" -> Glyph("chev-u", 24.dp, Color.White, 1.8f)
                            else -> Glyph("apps", 24.dp, Color.White, 1.8f)
                        }
                        BasicText(
                            item.text,
                            modifier = Modifier.padding(top = 8.dp),
                            style = TextStyle(fontSize = 12.sp, color = Color.White),
                        )
                    }
                }
                repeat(6 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

private data class Quad(val type: String, val key: String, val text: String)

@Composable
private fun FnBoard(
    state: KeymapState,
    onToast: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val items = listOf(
        "keyboard" to "呼出键盘",
        "desk" to "显示桌面",
        "image" to "截图",
        "eye-off" to "隐藏键位",
    )
    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 30.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items.forEach { (icon, label) ->
                TileButton(
                    modifier = Modifier.weight(1f),
                    title = label,
                    onClick = {
                        state.addKey(KeymapKeyType.FN, label, icon)
                        onToast("已添加「$label」，拖到合适的位置")
                    },
                ) {
                    Glyph(icon, 24.dp, Color.White, 1.8f)
                    BasicText(
                        label,
                        modifier = Modifier.padding(top = 8.dp),
                        style = TextStyle(fontSize = 12.sp, color = Color.White),
                    )
                }
            }
        }
        Spacer(Modifier.weight(2f))
    }
}

@Composable
private fun TileButton(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(
        if (pressed) RemotePalette.blue else Color(0xFF2A2A2E),
        spring(stiffness = 900f),
        label = "tile",
    )
    Box(
        modifier = modifier
            .height(92.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) { content() }
    }
}

private fun addComboPart(state: KeymapState, label: String, onToast: (String) -> Unit) {
    if (state.combo.size >= 4) {
        onToast("组合键最多 4 个按键")
        return
    }
    state.combo = state.combo + label
}

/** 操作 → 按键映射 → 其他设置。 */
@Composable
fun KeymapSettingsPage(
    state: KeymapState,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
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
                    BasicText("双指缩放", modifier = Modifier.weight(1f), style = TextStyle(fontSize = 14.sp, color = Color.White))
                    OreachSwitch(checked = state.pinchZoom, onCheckedChange = { state.pinchZoom = it })
                }
            }
        }
        RemoteSectionTitle("操作反馈")
        PanelCard {
            Row(
                modifier = Modifier.fillMaxWidth().height(50.dp).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText("点击按键时震动", modifier = Modifier.weight(1f), style = TextStyle(fontSize = 14.sp, color = Color.White))
                OreachSwitch(checked = state.vibrate, onCheckedChange = { state.vibrate = it })
            }
        }
    }
}

@Composable
private fun SliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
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
                                    SegmentOption("跟随鼠标移动"),
                                    SegmentOption("左键按住拖拽"),
                                    SegmentOption("右键按住拖拽"),
                                    SegmentOption("中键按住拖拽"),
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
                                options = listOf(SegmentOption("全屏"), SegmentOption("右半屏")),
                                selectedIndex = if (v.area == "full") 0 else 1,
                                onSelect = { index ->
                                    state.set3d { d -> d.copy(area = if (index == 0) "full" else "right") }
                                },
                                modifier = Modifier.width(132.dp),
                                mini = true,
                            )
                        }
                        SliderRow("X 轴灵敏度", v.x.toFloat(), 0f..100f) {
                            state.set3d { d -> d.copy(x = it.toInt()) }
                        }
                        OreachDivider()
                        SliderRow("Y 轴灵敏度", v.y.toFloat(), 0f..100f) {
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
        OreachSwitch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

/** 给远控操作面板复用的键位统计。 */
fun KeymapState.summary(): String = "$name · ${keys.size} 个键位"
