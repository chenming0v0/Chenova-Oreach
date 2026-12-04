// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.diagnostics

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import io.github.chenming0v0.oreach.ui.integration.UiDiagnostics
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun rememberAndroidDiagnostics(owner: AndroidDiagnostics): UiDiagnostics {
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) owner.export(uri)
    }
    return remember(owner, save) {
        object : UiDiagnostics {
            override val state = owner.state
            override fun setEnabled(enabled: Boolean) = owner.setEnabled(enabled)
            override fun record(event: String) = owner.record(event)
            override fun export() {
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())
                try { save.launch("Chenova-Oreach-logs-$stamp.zip") }
                catch (_: Exception) { owner.exportUnavailable() }
            }
        }
    }
}
