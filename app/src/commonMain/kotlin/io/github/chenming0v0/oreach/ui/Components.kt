// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.domain.Notice
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun Section(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = modifier.fillMaxWidth(), cornerRadius = ComponentTokens.cardRadius, insideMargin = PaddingValues(ComponentTokens.cardPadding)) {
        Column(verticalArrangement = Arrangement.spacedBy(ComponentTokens.itemGap)) {
            Text(title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
internal fun Hint(text: String) {
    Text(text, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = 14.sp, lineHeight = 21.sp)
}

@Composable
internal fun SelectableValue(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Hint(label)
        SelectionContainer { Text(value, fontSize = 14.sp, fontFamily = FontFamily.Monospace) }
    }
}

@Composable
internal fun NoticeCard(notice: Notice?) {
    if (notice != null) Section("操作提示") {
        Text(notice.message, color = MiuixTheme.colorScheme.error)
        Hint("诊断代码：${notice.code}")
        notice.remoteCode?.let { Hint("远端诊断代码：$it") }
    }
}

@Composable
internal fun Action(text: String, enabled: Boolean = true, primary: Boolean = false, onClick: () -> Unit) {
    Button(
        onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = ComponentTokens.touchTarget),
        colors = if (primary) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors(),
    ) { Text(text) }
}

@Composable
internal fun Input(
    label: String, value: String, onChange: (String) -> Unit,
    enabled: Boolean = true, multiline: Boolean = false, password: Boolean = false,
) {
    TextField(
        value = value, onValueChange = onChange, label = label, modifier = Modifier.fillMaxWidth(),
        enabled = enabled, singleLine = !multiline, maxLines = if (multiline) 5 else 1,
        keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else KeyboardType.Text),
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
    )
}

@Composable
internal fun PreviewNotice() {
    Hint("当前可验证设备身份和加密通路；远程画面、声音与输入控制正在接入。")
}
