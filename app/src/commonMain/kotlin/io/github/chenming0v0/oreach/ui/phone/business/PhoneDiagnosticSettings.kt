// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.ui.integration.LocalUiDiagnostics

@Composable
internal fun DiagnosticSettings() {
    val diagnostics = LocalUiDiagnostics.current ?: return
    val status by diagnostics.state.collectAsState()
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        PText("记录诊断日志", PhoneType.body, modifier = Modifier.weight(1f))
        PhoneSwitch(status.enabled, onToggle = { diagnostics.setEnabled(!status.enabled) }, label = "记录诊断日志")
    }
    Footnote("开启后复现问题；如果应用退出，重新打开后从这里导出日志。")
    Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) {
        PhoneButton(if (status.exporting) "正在导出…" else "导出诊断日志", Modifier.fillMaxWidth(), primary = false,
            enabled = status.hasLogs && !status.exporting, onClick = diagnostics::export)
    }
    status.message?.let { Footnote(it) }
}
