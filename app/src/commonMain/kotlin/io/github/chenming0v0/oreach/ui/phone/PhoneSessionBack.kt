// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf

internal val LocalPhoneBack = staticCompositionLocalOf<PhoneBackController?> { null }

@Composable
internal fun BindPhoneSessionBack(onBack: () -> Boolean) {
    val controller = LocalPhoneBack.current ?: return
    val latest = rememberUpdatedState(onBack)
    DisposableEffect(controller) {
        val handler = { latest.value() }
        controller.sessionHandler = handler
        onDispose { if (controller.sessionHandler === handler) controller.sessionHandler = null }
    }
}
