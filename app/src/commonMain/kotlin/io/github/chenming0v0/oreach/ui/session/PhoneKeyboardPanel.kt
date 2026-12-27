// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import io.github.chenming0v0.oreach.ui.theme.OreachTheme
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.theme.rememberPrototypeIndicator
import io.github.chenming0v0.oreach.ui.theme.PrototypeEnter
import io.github.chenming0v0.oreach.ui.theme.prototypeEnter

@Composable
internal fun PhoneKeyboardPanel(
    state: RemoteSessionState,
    input: RemoteInputController,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onToast: (String) -> Unit = {},
) {
    val current = state.keyboardTab ?: return
    val keysEnabled = input.enabled && state.actions.keyboardAvailable
    DisposableEffect(input) { onDispose { input.releaseAll(); state.modifiers = emptyList() } }
    // 面板空白也参与命中测试，触摸由面板内的按键处理，避免落到底层视频。
    Column(modifier.background(RemotePalette.keyboard).drawWithContent {
        drawContent()
        drawRect(Color.White.copy(alpha = 0.08f), size = androidx.compose.ui.geometry.Size(size.width, 1.dp.toPx()))
    }.pointerInput(Unit) {}) {
        Box(Modifier.fillMaxWidth().height(40.dp).background(RemotePalette.keyboardHead)) {
            val indicator = rememberPrototypeIndicator()
            Box(Modifier.align(Alignment.Center)) {
                Row(horizontalArrangement = Arrangement.spacedBy(60.dp)) {
                    for (tab in state.phoneKeyboardTabs) {
                        val active = tab == current
                        Box(indicator.anchor(tab).height(40.dp).clickable(role = Role.Tab, enabled = input.enabled) {
                            input.releaseAll()
                            state.openPhoneKeyboard(tab)
                        }.semantics { selected = active }, contentAlignment = Alignment.Center) {
                            BasicText(tab.label, style = TextStyle(fontFamily = OreachTheme.type.fontFamily,
                                fontSize = 14.5.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) RemotePalette.blue else RemotePalette.white75,
                            ))
                        }
                    }
                }
                indicator.Track(current, RemotePalette.blue, 2.5.dp, Modifier.align(Alignment.BottomStart))
            }
            Box(
                Modifier.align(Alignment.CenterEnd).padding(end = 34.dp).size(26.dp)
                    .background(Color(0xFFE9E9EC), CircleShape)
                    .semantics { contentDescription = "收起键盘" }
                    .clickable(role = Role.Button, onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Glyph("close", 14.dp, RemotePalette.keyboard, 2.8f)
            }
        }
        when (current) {
            RemoteKeyboardTab.IME -> Unit
            RemoteKeyboardTab.PC, RemoteKeyboardTab.SHORTCUTS -> {
                Box(Modifier.weight(1f).fillMaxWidth().padding(start = 34.dp, end = 34.dp, top = 8.dp, bottom = 10.dp)
                    .prototypeEnter(kind = PrototypeEnter.Page, sequenceKey = current to state.keyboardPage)) {
                    if (current == RemoteKeyboardTab.PC) PcKeyboard(state, input, keysEnabled, swipe = true)
                    else ShortcutKeyboard(keysEnabled, onKey = input::chord, onEdit = { onToast("快捷键编辑暂未开放") })
                }
            }
        }
    }
}
