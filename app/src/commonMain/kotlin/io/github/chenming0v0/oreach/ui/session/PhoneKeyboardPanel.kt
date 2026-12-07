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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.theme.rememberPrototypeIndicator

@Composable
internal fun PhoneKeyboardPanel(
    state: RemoteSessionState,
    input: RemoteInputController,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val current = state.keyboardTab ?: return
    val keysEnabled = input.enabled && state.actions.keyboardAvailable
    DisposableEffect(input) { onDispose { input.releaseAll(); state.modifiers = emptyList() } }
    // 面板空白也参与命中测试，触摸由面板内的按键处理，避免落到底层视频。
    Column(modifier.background(RemotePalette.keyboard).pointerInput(Unit) {}) {
        Row(
            Modifier.fillMaxWidth().height(40.dp).background(RemotePalette.keyboardHead).padding(horizontal = 34.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (tab in state.phoneKeyboardTabs) {
                val active = tab == current
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    val indicator = rememberPrototypeIndicator()
                    Box(Modifier.fillMaxSize().clickable(role = Role.Tab, enabled = input.enabled) {
                        input.releaseAll()
                        state.openPhoneKeyboard(tab)
                    }.semantics { selected = active }, contentAlignment = Alignment.Center) {
                        BasicText(tab.label, modifier = indicator.anchor(tab),
                            style = TextStyle(fontSize = 14.5.sp, color = if (active) RemotePalette.blue else RemotePalette.white75))
                        if (active) indicator.Track(tab, RemotePalette.blue, 2.5.dp, Modifier.align(Alignment.BottomStart))
                    }
                }
            }
            Box(
                Modifier.size(40.dp).semantics { contentDescription = "收起键盘" }
                    .clickable(role = Role.Button, onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(20.dp).background(Color(0xFFE9E9EC), CircleShape), contentAlignment = Alignment.Center) {
                    Glyph("close", 12.dp, RemotePalette.keyboard, 2.8f)
                }
            }
        }
        when (current) {
            RemoteKeyboardTab.IME -> Unit
            RemoteKeyboardTab.PC, RemoteKeyboardTab.SHORTCUTS -> {
                Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                    if (current == RemoteKeyboardTab.PC) PcKeyboard(state, input, keysEnabled)
                    else ShortcutKeyboard(keysEnabled, onKey = input::chord)
                }
            }
        }
    }
}
