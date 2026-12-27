// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.keymap

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.session.Glyph
import io.github.chenming0v0.oreach.ui.session.RemotePalette
import io.github.chenming0v0.oreach.ui.session.SinkBox
import io.github.chenming0v0.oreach.ui.session.rememberLoopFraction
import io.github.chenming0v0.oreach.ui.theme.LocalPrototypeMotion
import io.github.chenming0v0.oreach.ui.theme.OreachMotion
import io.github.chenming0v0.oreach.ui.theme.PrototypeEnter
import io.github.chenming0v0.oreach.ui.theme.prototypeEnter
import io.github.chenming0v0.oreach.ui.theme.rememberPrototypeIndicator

@Composable
internal fun KeymapPickPage(
    state: KeymapState,
    onToast: (String) -> Unit,
) {
    val combo = state.pick == KeymapPick.COMBO
    Box(Modifier.fillMaxSize().prototypeEnter(kind = PrototypeEnter.Bottom, sequenceKey = state.pick).background(RemotePalette.page)) {
        Column(Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .background(RemotePalette.pageHead)
                    .padding(horizontal = 30.dp),
            ) {
                SinkBox(
                    onClick = { state.enterPick(null) },
                    modifier = Modifier.align(Alignment.CenterStart).size(32.dp).semantics { contentDescription = "返回" },
                    shape = RoundedCornerShape(10.dp),
                    color = Color.Transparent,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Glyph("chev-l", 22.dp, Color.White, 2f)
                    }
                }
                Box(Modifier.align(Alignment.Center).padding(horizontal = if (combo) 110.dp else 34.dp), contentAlignment = Alignment.Center) {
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
                        style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 14.sp, color = Color.White.copy(alpha = 0.86f)),
                    )
                }
                if (combo) {
                    Row(Modifier.align(Alignment.CenterEnd).padding(end = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmallAction("清空") { state.combo = emptyList() }
                        SmallAction("保存", primary = true, enabled = state.combo.size >= 2) {
                            val added = state.addCombo()
                            if (added != null) onToast("已添加组合键「${added.label}」")
                        }
                    }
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
internal fun SmallAction(
    label: String,
    primary: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    SinkBox(
        onClick = { if (enabled) onClick() },
        enabled = enabled,
        modifier = Modifier.height(30.dp).graphicsLayer { alpha = if (enabled) 1f else 0.35f },
        shape = RoundedCornerShape(10.dp),
        color = if (primary) RemotePalette.blue else Color.White.copy(alpha = 0.1f),
    ) {
        Box(
            Modifier.padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(label, style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.sp, color = Color.White))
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
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { index ->
            if (index > 0) {
                BasicText(
                    "+",
                    modifier = Modifier.width(16.dp),
                    style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 18.sp, color = Color.White.copy(alpha = 0.5f), textAlign = TextAlign.Center),
                )
            }
            val keyLabel = state.combo.getOrNull(index)
            val filled = keyLabel != null
            val next = index == state.combo.size
            val motion = LocalPrototypeMotion.current
            val breath = if (next && !motion.reduced) {
                val fraction = rememberLoopFraction(1600)
                1f - .45f * OreachMotion.inOut.transform(2f * minOf(fraction, 1f - fraction))
            } else 1f
            val entry = remember(keyLabel, motion.reduced) { Animatable(if (filled && !motion.reduced) 0f else 1f) }
            LaunchedEffect(entry) { if (entry.value < 1f) entry.animateTo(1f, tween(450, easing = OreachMotion.bounce)) }
            Box(
                modifier = Modifier
                    .widthIn(min = 70.dp)
                    .height(36.dp)
                    .graphicsLayer {
                        alpha = breath * entry.value.coerceIn(0f, 1f)
                        scaleX = .4f + .6f * entry.value
                        scaleY = scaleX
                    }
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (filled) RemotePalette.blue else {
                            if (next) RemotePalette.blue.copy(alpha = 0.1f) else Color.White.copy(alpha = 0.08f)
                        },
                    )
                    .then(
                        if (next) {
                            Modifier.keymapDashedOutline(RemotePalette.blue, 10.dp)
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    keyLabel ?: "请添加",
                    style = TextStyle(fontFamily = OreachTheme.type.fontFamily,
                        fontSize = 13.sp,
                        fontWeight = if (filled) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (filled) Color.White else Color.White.copy(alpha = if (next) 0.8f else 0.5f),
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
    val indicator = rememberPrototypeIndicator()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(32.dp)
            .background(Color(0xFF19191C))
            .padding(horizontal = 40.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(26.dp)) {
        tabs.forEach { (tab, label) ->
            val on = state.tab == tab
            Box(
                modifier = indicator.anchor(tab)
                    .height(32.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { state.switchTab(tab) },
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    label,
                    style = TextStyle(fontFamily = OreachTheme.type.fontFamily,
                        fontSize = 13.sp,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (on) RemotePalette.blue else Color.White.copy(alpha = 0.62f),
                    ),
                )
            }
        }
        }
        indicator.Track(state.tab, RemotePalette.blue, 2.5.dp, Modifier.align(Alignment.BottomStart),
            motion = tween(620, easing = OreachMotion.spring))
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
                                        addComboPart(state, spec.send, onToast)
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
            KeymapSideSegment(
                state = state,
                modifier = Modifier.weight(1f).fillMaxWidth(),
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
                                    val send = if (state.side == KeymapSide.NUM && label != "NumLk") "Num$label" else label
                                    if (state.pick == KeymapPick.COMBO) {
                                        addComboPart(state, send, onToast)
                                    } else {
                                        state.addKey(KeymapKeyType.KEY, send)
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
private fun KeymapSideSegment(state: KeymapState, modifier: Modifier = Modifier) {
    val indicator = rememberPrototypeIndicator()
    BoxWithConstraints(modifier.clip(RoundedCornerShape(9.dp)).background(Color.White.copy(alpha = 0.08f)).padding(2.dp)) {
        indicator.Track(state.side, RemotePalette.blue, maxHeight, corner = 7.dp,
            motion = tween(300, easing = OreachMotion.out))
        Row(Modifier.fillMaxSize().selectableGroup()) {
            listOf(KeymapSide.CTRL to "控制键", KeymapSide.NUM to "数字键").forEach { (side, label) ->
                val selected = state.side == side
                Box(indicator.anchor(side).weight(1f).fillMaxHeight().selectable(
                    selected = selected,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { state.side = side }, contentAlignment = Alignment.Center) {
                    BasicText(label, style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = Color.White.copy(alpha = if (selected) 1f else 0.7f)))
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
            BasicText(label, style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 11.5.sp, color = Color.White))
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
                row.forEachIndexed { index, item ->
                    TileButton(
                        modifier = Modifier.weight(1f),
                        title = item.text,
                        stagger = index,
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
                            style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.sp, color = Color.White),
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
            items.forEachIndexed { index, (icon, label) ->
                TileButton(
                    modifier = Modifier.weight(1f),
                    title = label,
                    stagger = index,
                    onClick = {
                        state.addKey(KeymapKeyType.FN, label, icon)
                        onToast("已添加「$label」，拖到合适的位置")
                    },
                ) {
                    Glyph(icon, 24.dp, Color.White, 1.8f)
                    BasicText(
                        label,
                        modifier = Modifier.padding(top = 8.dp),
                        style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.sp, color = Color.White),
                    )
                }
            }
            repeat(6 - items.size) { Spacer(Modifier.weight(1f)) }
        }
        Spacer(Modifier.weight(2f))
    }
}

@Composable
private fun TileButton(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    stagger: Int = 0,
    content: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(
        if (pressed) RemotePalette.blue else Color(0xFF2A2A2E),
        spring(stiffness = 900f),
        label = "tile",
    )
    val scale by animateFloatAsState(
        if (pressed) 0.94f else 1f,
        spring(dampingRatio = 0.45f, stiffness = 900f),
        label = "tile-scale",
    )
    Box(
        modifier = modifier
            .height(92.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .prototypeEnter(stagger, PrototypeEnter.ListItem, title)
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
