// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.StateFlow

data class UiDiagnosticsState(
    val enabled: Boolean = false,
    val hasLogs: Boolean = false,
    val exporting: Boolean = false,
    val message: String? = null,
)

interface UiDiagnostics {
    val state: StateFlow<UiDiagnosticsState>
    fun setEnabled(enabled: Boolean)
    fun export()
    fun record(event: String)
}

val LocalUiDiagnostics = staticCompositionLocalOf<UiDiagnostics?> { null }
