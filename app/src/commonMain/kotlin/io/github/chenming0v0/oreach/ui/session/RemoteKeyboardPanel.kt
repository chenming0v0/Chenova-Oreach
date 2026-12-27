// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.theme.PrototypeEnter
import io.github.chenming0v0.oreach.ui.theme.prototypeEnter
import io.github.chenming0v0.oreach.ui.theme.rememberPrototypeIndicator

/* —— 键盘面板：输入法 / 快捷键 / 电脑键盘 —— */

private val imeRows = listOf(
    "qwertyuiop" to "1234567890",
    "asdfghjkl" to "~!@#%^&*?",
    "zxcvbnm" to "()-_:;/",
)

private val shortcutItems = listOf(
    "Alt+Space" to "窗口菜单",
    "Ctrl+Alt+A" to "截图",
    "Ctrl+Shift+Esc" to "任务管理器",
    "Caps Lock" to "大小写锁定",
    "Ctrl+C" to "复制",
    "Ctrl+V" to "粘贴",
    "Ctrl+X" to "剪切",
    "Ctrl+A" to "全选",
    "Ctrl+Z" to "撤销",
    "Ctrl+S" to "保存",
    "Win" to "开始",
    "Win+D" to "显示桌面",
    "Win+Tab" to "切换窗口",
    "Win+L" to "锁定屏幕",
)

private data class PcKey(val label: String, val key: String = label, val weight: Float = 1f)

private val pcFirstPage = listOf(
    listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").map { PcKey(it) },
    listOf("Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P").map { PcKey(it) },
    listOf("A", "S", "D", "F", "G", "H", "J", "K", "L").map { PcKey(it) } + PcKey("⌫", "Backspace"),
    listOf("Z", "X", "C", "V", "B", "N", "M").map { PcKey(it) } +
        PcKey("Space", "Space", 1.5f) + PcKey("Enter", "Enter", 1.5f),
)

private val pcSecondPage = listOf(
    listOf(
        PcKey("- _", "-"), PcKey("= +", "="), PcKey("[ {", "["), PcKey("] }", "]"),
        PcKey("\\ |", "\\"), PcKey("; :", ";"), PcKey("' \"", "'"), PcKey(", <", ","),
        PcKey(". >", "."), PcKey("/ ?", "/"),
    ),
    listOf("F1", "F2", "F3", "F4", "PrtSc", "ScrLk", "Pause", "Esc", "Tab").map { PcKey(it) } +
        PcKey("` ~", "`"),
    listOf("F5", "F6", "F7", "F8", "Ins", "Home", "PgUp").map { PcKey(it) } +
        PcKey("Caps", "CapsLock") + PcKey("▲", "↑") + PcKey(""),
    listOf("F9", "F10", "F11", "F12", "Del", "End", "PgDn").map { PcKey(it) } +
        PcKey("◀", "←") + PcKey("▼", "↓") + PcKey("▶", "→"),
)

@Composable
fun RemoteKeyboardPanel(
    state: RemoteSessionState,
    input: RemoteInputController,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onToast: (String) -> Unit = {},
) {
    DisposableEffect(input) { onDispose { input.releaseAll(); state.modifiers = emptyList() } }
    val keyboardEnabled = input.enabled && state.actions.keyboardAvailable
    val textEnabled = input.enabled && state.actions.textAvailable
    val keyboardTab = state.keyboardTab
    val keyboardPage = if (keyboardTab == RemoteKeyboardTab.PC) state.keyboardPage else null
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(RemotePalette.keyboard)
            .drawWithContent {
                drawContent()
                drawRect(Color.White.copy(alpha = 0.08f), size = androidx.compose.ui.geometry.Size(size.width, 1.dp.toPx()))
            },
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().height(40.dp).background(RemotePalette.keyboardHead),
        ) {
            val indicator = rememberPrototypeIndicator()
            Box(Modifier.align(Alignment.Center)) {
            Row(horizontalArrangement = Arrangement.spacedBy(60.dp)) {
                listOf(RemoteKeyboardTab.IME, RemoteKeyboardTab.SHORTCUTS, RemoteKeyboardTab.PC).forEach { tab ->
                    val on = keyboardTab == tab
                    Box(
                        modifier = indicator.anchor(tab)
                            .height(40.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                input.releaseAll()
                                state.modifiers = emptyList()
                                state.lastKeyboardTab = tab
                                state.keyboardTab = tab
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(
                            tab.label,
                            style = TextStyle(fontFamily = OreachTheme.type.fontFamily,
                                fontSize = 14.5.sp,
                                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (on) RemotePalette.blue else Color.White.copy(alpha = 0.75f),
                            ),
                        )
                    }
                }
            }
                indicator.Track(keyboardTab, RemotePalette.blue, 2.5.dp, Modifier.align(Alignment.BottomStart))
            }
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 34.dp)
                    .size(26.dp)
                    .background(Color(0xFFE9E9EC), CircleShape)
                    .semantics { contentDescription = "收起键盘" }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onClose,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Glyph("close", 14.dp, Color(0xFF161618), 2.8f)
            }
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(start = 34.dp, end = 34.dp, top = 8.dp, bottom = 10.dp)
                .prototypeEnter(kind = PrototypeEnter.Page, sequenceKey = keyboardTab to keyboardPage),
        ) {
            when (keyboardTab) {
                RemoteKeyboardTab.IME -> ImeKeyboard(state, input, textEnabled, keyboardEnabled, onClose, onToast)
                RemoteKeyboardTab.SHORTCUTS -> ShortcutKeyboard(keyboardEnabled, onKey = input::chord, onEdit = { onToast("快捷键编辑暂未开放") })
                RemoteKeyboardTab.PC -> PcKeyboard(state, input, keyboardEnabled)
                null -> Unit
            }
        }
    }
}

@Composable
private fun ImeKeyboard(state: RemoteSessionState, input: RemoteInputController, textEnabled: Boolean,
    keyboardEnabled: Boolean, onClose: () -> Unit, onToast: (String) -> Unit) {
    val draft = state.imeDraft
    val canSend = textEnabled && state.actions.submitTypedText != null
    val sendEnabled = canSend && draft.isNotEmpty() && !state.imeSending
    var shifted by remember { mutableStateOf(false) }
    var symbols by remember { mutableStateOf(false) }
    var numbers by remember { mutableStateOf(false) }
    val onKey: (String) -> Unit = { value ->
        when (value) {
            "Shift" -> shifted = !shifted
            "符号" -> { symbols = !symbols; numbers = false }
            "数字" -> { numbers = !numbers; symbols = false }
            "中/英" -> if (keyboardEnabled) input.chord("Ctrl+Space") else Unit
            "Backspace" -> if (keyboardEnabled) input.chord("Backspace") else Unit
            "回车" -> if (keyboardEnabled) input.chord("Enter") else Unit
            "空格" -> if (textEnabled) input.text(" ") else Unit
            else -> if (textEnabled) input.text(if (shifted) value.uppercase() else value) else Unit
        }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().height(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicTextField(
                value = draft, onValueChange = state::editImeDraft, enabled = canSend,
                modifier = Modifier.weight(1f).height(24.dp),
                textStyle = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.sp, color = Color.White),
                decorationBox = { field ->
                    if (draft.isEmpty()) BasicText(if (canSend) "点此用系统输入法输入，完成后点发送" else "当前会话不支持文本输入",
                        style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.sp, color = Color.Gray))
                    field()
                },
            )
            BasicText(if (state.imeSending) "发送中…" else "发送",
                Modifier.clickable(enabled = sendEnabled) {
                    if (input.enabled) state.sendImeDraft { onToast("发送未确认，草稿已保留") }
                }, style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.sp, color = if (sendEnabled) RemotePalette.blue else Color.Gray))
            Spacer(Modifier.width(18.dp))
            Glyph("keyboard", 18.dp, Color.White.copy(alpha = 0.78f), 1.7f)
            Spacer(Modifier.width(18.dp))
            Glyph("mic", 18.dp, Color.White.copy(alpha = 0.78f), 1.7f)
            Spacer(Modifier.weight(1f))
            BasicText(
                "收起",
                modifier = Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onClose() },
                style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 12.5.sp, color = Color.White.copy(alpha = 0.85f)),
            )
        }
        ImeRow(chars = if (numbers) "1234567890" else if (symbols) "!@#$%^&*()" else imeRows[0].first, hints = imeRows[0].second, onKey = onKey, enabled = textEnabled)
        ImeRow(chars = imeRows[1].first, hints = imeRows[1].second, onKey = onKey, inset = true, enabled = textEnabled)
        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ImeFunctionKey("⇧", "Shift", 1.4f, onKey)
            imeRows[2].first.forEachIndexed { index, char ->
                ImeKey(
                    label = char.toString(),
                    hint = imeRows[2].second[index].toString(),
                    modifier = Modifier.weight(1f),
                    enabled = textEnabled,
                    onClick = { onKey(char.toString()) },
                )
            }
            ImeFunctionKey("", "Backspace", 1.4f, onKey, icon = "backspace", enabled = keyboardEnabled)
        }
        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ImeFunctionKey("符", "符号", 1.4f, onKey)
            ImeFunctionKey("123", "数字", 1.4f, onKey)
            ImeKey(label = "，", modifier = Modifier.weight(1f), enabled = textEnabled, onClick = { onKey("，") })
            ImeKey(label = "空格", modifier = Modifier.weight(3.4f), enabled = textEnabled, onClick = { onKey("空格") })
            ImeKey(label = "。", modifier = Modifier.weight(1f), enabled = textEnabled, onClick = { onKey("。") })
            ImeFunctionKey("中/英", "中/英", 1.4f, onKey, enabled = keyboardEnabled)
            ImeFunctionKey("回车", "回车", 1.4f, onKey, primary = true, enabled = keyboardEnabled)
        }
    }
}

@Composable
private fun ColumnScope.ImeRow(chars: String, hints: String, onKey: (String) -> Unit, enabled: Boolean, inset: Boolean = false) {
    Row(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth(if (inset) 0.91f else 1f)
            .align(Alignment.CenterHorizontally),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        chars.forEachIndexed { index, char ->
            ImeKey(
                label = char.toString(),
                hint = hints.getOrNull(index)?.toString(),
                modifier = Modifier.weight(1f),
                enabled = enabled,
                onClick = { onKey(char.toString()) },
            )
        }
    }
}

@Composable
private fun ImeKey(
    label: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(
        if (pressed) Color(0xFF45454C) else Color(0xFF3A3A3F),
        spring(stiffness = 1000f),
        label = "ime-key",
    )
    Box(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(9.dp))
            .background(bg)
            .graphicsLayer { alpha = if (enabled) 1f else .55f }
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        hint?.let {
            BasicText(
                it,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 2.dp),
                style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 9.sp, color = Color.White.copy(alpha = 0.5f)),
            )
        }
        BasicText(label, style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = if (label.length > 1) 13.sp else 16.sp, color = Color.White))
    }
}

@Composable
private fun RowScope.ImeFunctionKey(
    label: String,
    send: String,
    weight: Float,
    onKey: (String) -> Unit,
    icon: String? = null,
    primary: Boolean = false,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(
        if (pressed) Color(0xFF45454C) else if (primary) RemotePalette.blue else Color(0xFF2A2A2E),
        spring(stiffness = 1000f),
        label = "ime-fn",
    )
    Box(
        modifier = Modifier
            .weight(weight)
            .fillMaxSize()
            .clip(RoundedCornerShape(9.dp))
            .background(bg)
            .graphicsLayer { alpha = if (enabled) 1f else .55f }
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
            ) { onKey(send) },
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) {
            Glyph(icon, 18.dp, Color.White, 1.7f)
        } else {
            BasicText(label, style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.sp, color = Color.White))
        }
    }
}

@Composable
internal fun ShortcutKeyboard(enabled: Boolean, onKey: (String) -> Unit, onEdit: (() -> Unit)? = null) {
    val cells = buildList {
        if (onEdit != null) add(ShortcutCell("编辑", "编辑快捷键", true, null))
        shortcutItems.forEach { (key, desc) -> add(ShortcutCell(key, desc, false, key)) }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        cells.chunked(5).forEach { row ->
            Row(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                row.forEach { cell ->
                    ShortcutTile(
                        cell = cell,
                        modifier = Modifier.weight(1f),
                        enabled = enabled || cell.edit,
                        onClick = {
                            if (cell.edit) onEdit?.invoke() else cell.key?.let(onKey)
                        },
                    )
                }
                repeat(5 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

private data class ShortcutCell(val label: String, val desc: String, val edit: Boolean, val key: String?)

@Composable
private fun ShortcutTile(
    cell: ShortcutCell,
    modifier: Modifier,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(
        if (pressed) Color(0xFF45454C) else Color(0xFF2C2C30),
        spring(stiffness = 1000f),
        label = "shortcut",
    )
    Column(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(12.dp))
            .then(
                if (cell.edit) {
                    Modifier.drawBehind {
                        drawRoundRect(
                            color = RemotePalette.blue.copy(alpha = 0.55f),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx()),
                            style = Stroke(
                                width = 1.5.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())),
                            ),
                        )
                    }
                } else {
                    Modifier.background(bg)
                },
            )
            .graphicsLayer { alpha = if (enabled) 1f else .55f }
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (cell.edit) {
            Glyph("pencil", 18.dp, RemotePalette.blue, 1.8f)
            Spacer(Modifier.height(3.dp))
            BasicText(cell.label, style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 11.5.sp, color = RemotePalette.blue))
        } else {
            BasicText(
                cell.label,
                style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            BasicText(
                cell.desc,
                style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 11.5.sp, color = Color.White.copy(alpha = 0.6f)),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun PcKeyboard(state: RemoteSessionState, input: RemoteInputController, enabled: Boolean, swipe: Boolean = false) {
    val modifiers = listOf("Ctrl", "Shift", "Alt", "Win")
    val rows = if (state.keyboardPage == 0) pcFirstPage else pcSecondPage
    val paging = if (swipe && enabled) Modifier.keyboardPaging(state) else Modifier
    Column(Modifier.fillMaxSize().then(paging), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PcComboKey(
                combo = state.comboMode,
                modifier = Modifier.weight(1.7f),
                onClick = {
                    state.comboMode = !state.comboMode
                    if (!state.comboMode) state.modifiers = emptyList()
                },
            )
            modifiers.forEach { modifier ->
                val on = modifier in state.modifiers
                PcKeycap(
                    label = modifier,
                    icon = if (modifier == "Win") "win" else null,
                    modifier = Modifier.weight(2f),
                    highlighted = on,
                    enabled = enabled,
                    onClick = {
                        state.modifiers = if (on) {
                            state.modifiers.filterNot { it == modifier }
                        } else {
                            modifiers.filter { it == modifier || it in state.modifiers }
                        }
                    },
                )
            }
        }
        rows.forEach { row ->
            Row(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                row.forEach { key ->
                    if (key.label.isEmpty()) {
                        Spacer(Modifier.weight(key.weight))
                    } else {
                        PcKeycap(
                            label = key.label,
                            modifier = Modifier.weight(key.weight),
                            input = if (swipe) null else input,
                            enabled = enabled,
                            buttons = remoteChord((state.modifiers + key.key).joinToString("+")),
                            onClick = {
                                if (swipe) input.tap(remoteChord((state.modifiers + key.key).joinToString("+")))
                                if (!state.comboMode) state.modifiers = emptyList()
                            },
                        )
                    }
                }
            }
        }
        Row(
            modifier = Modifier.height(8.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(2) { index ->
                Box(
                    Modifier
                        .size(if (state.keyboardPage == index) 34.dp else 26.dp, 8.dp)
                        .semantics { contentDescription = "第 ${index + 1} 页"; selected = state.keyboardPage == index }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Button,
                        ) { state.keyboardPage = index },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(if (state.keyboardPage == index) 26.dp else 18.dp, 4.dp).background(
                        if (state.keyboardPage == index) Color.White else Color.White.copy(alpha = 0.3f),
                        RoundedCornerShape(2.dp),
                    ))
                }
            }
        }
    }
}

@Composable
private fun PcComboKey(
    combo: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(8.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(18.dp)
                .then(
                    if (combo) {
                        Modifier.background(RemotePalette.blue, RoundedCornerShape(5.dp))
                    } else {
                        Modifier.border(1.6.dp, Color.White.copy(alpha = 0.7f), RoundedCornerShape(5.dp))
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (combo) Glyph("check", 13.dp, Color.White, 3f)
        }
        BasicText("组合键模式", style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.sp, color = Color.White))
    }
}

@Composable
internal fun PcKeycap(
    label: String?,
    modifier: Modifier,
    highlighted: Boolean = false,
    icon: String? = null,
    input: RemoteInputController? = null,
    buttons: List<RemoteButton> = emptyList(),
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val clicked by interaction.collectIsPressedAsState()
    var held by remember { mutableStateOf(false) }
    val pressed = clicked || held
    val bg by animateColorAsState(
        if (highlighted) RemotePalette.blue else if (pressed) Color(0xFF45454C) else Color(0xFF2C2C30),
        spring(stiffness = 1000f),
        label = "pc-key",
    )
    Box(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .graphicsLayer { alpha = if (enabled) 1f else .55f }
            .then(if (icon != null) Modifier.semantics { contentDescription = label.orEmpty() } else Modifier)
            .then(if (input != null && enabled) Modifier
                .remotePress(input, buttons, onPressed = { held = true }, onReleased = { held = false; onClick() })
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    onClick {
                        if (!input.enabled) false else { input.tap(buttons); onClick(); true }
                    }
                }
                else Modifier.clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) {
            Glyph(icon, 17.dp, Color.White, 1.8f)
        } else {
            BasicText(label.orEmpty(), style = TextStyle(fontFamily = OreachTheme.type.fontFamily, fontSize = 13.5.sp, color = Color.White))
        }
    }
}
