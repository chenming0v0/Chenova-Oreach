// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.session

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val imeKeys = listOf("Esc", "Tab", "←", "↑", "↓", "→", "Ctrl+A", "Ctrl+C", "Ctrl+V", "Backspace", "Enter")

@Composable
internal fun PhoneKeyboardPanel(
    state: RemoteSessionState,
    input: RemoteInputController,
    onClose: () -> Unit,
    onToast: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val current = state.keyboardTab ?: return
    val keysEnabled = input.enabled && state.actions.keyboardAvailable
    DisposableEffect(input) { onDispose { input.releaseAll(); state.modifiers = emptyList() } }
    Column(modifier.background(RemotePalette.keyboard)) {
        Row(
            Modifier.fillMaxWidth().height(38.dp).background(RemotePalette.keyboardHead).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (tab in state.phoneKeyboardTabs) {
                    val active = tab == current
                    Box(
                        Modifier.height(34.dp).clip(RoundedCornerShape(8.dp))
                            .background(if (active) RemotePalette.blue.copy(alpha = 0.18f) else Color.Transparent)
                            .semantics { selected = active }
                            .clickable(role = Role.Tab, enabled = input.enabled) {
                                input.releaseAll()
                                state.openPhoneKeyboard(tab)
                            }.padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(tab.label, style = TextStyle(fontSize = 14.sp, color = if (active) RemotePalette.blue else Color.White))
                    }
                }
            }
            Box(Modifier.fillMaxHeight().clickable(role = Role.Button, onClick = onClose).padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center) {
                BasicText("收起", style = TextStyle(fontSize = 14.sp, color = Color.White))
            }
        }
        when (current) {
            RemoteKeyboardTab.IME -> if (state.actions.keyboardAvailable) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (label in imeKeys) {
                        PcKeycap(label, Modifier.size(if (label.length > 3) 72.dp else 44.dp, 36.dp), input = input,
                            buttons = remember(label) { remoteChord(label) }, enabled = keysEnabled, onClick = {})
                    }
                }
            }
            RemoteKeyboardTab.DRAFT -> DraftEditor(state, input.enabled && state.actions.submitTypedText != null, onToast)
            RemoteKeyboardTab.PC, RemoteKeyboardTab.SHORTCUTS -> {
                Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                    if (current == RemoteKeyboardTab.PC) PcKeyboard(state, input, keysEnabled)
                    else ShortcutKeyboard(keysEnabled, onKey = input::chord)
                }
            }
        }
    }
}

@Composable
private fun DraftEditor(state: RemoteSessionState, enabled: Boolean, onToast: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    val ime = LocalSoftwareKeyboardController.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(
            value = state.imeDraft,
            onValueChange = state::editImeDraft,
            enabled = enabled,
            maxLines = 3,
            modifier = Modifier.weight(1f).focusRequester(focus).background(Color(0xFF303035), RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
            cursorBrush = SolidColor(RemotePalette.blue),
            decorationBox = { field ->
                Box {
                    if (state.imeDraft.isEmpty()) BasicText("在手机上编辑，点发送后输入到远端", style = TextStyle(fontSize = 14.sp, color = Color.Gray))
                    field()
                }
            },
        )
        val canSend = enabled && state.imeDraft.isNotEmpty() && !state.imeSending
        BasicText(if (state.imeSending) "发送中…" else "发送", Modifier.clickable(enabled = canSend, role = Role.Button) {
            state.sendImeDraft { onToast("发送未确认，草稿已保留") }
        }.padding(horizontal = 14.dp, vertical = 8.dp), style = TextStyle(fontSize = 14.sp, color = if (canSend) RemotePalette.blue else Color.Gray))
    }
    LaunchedEffect(enabled) {
        if (enabled) { focus.requestFocus(); ime?.show() }
    }
}
