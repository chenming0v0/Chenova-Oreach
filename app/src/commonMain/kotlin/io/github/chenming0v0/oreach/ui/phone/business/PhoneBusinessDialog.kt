// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.*
import io.github.chenming0v0.oreach.ui.theme.PrototypeModal

internal data class PhoneModalContext(val state: PhoneUiState, val modal: PhoneModal)
internal val LocalPhoneModal = staticCompositionLocalOf<PhoneModalContext> { error("缺少手机弹窗宿主") }

@Composable
internal fun BusinessDialog(wide: Boolean = false, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val context = LocalPhoneModal.current
    PrototypeModal(visible = !context.modal.closing, onDismiss = onDismiss,
        onHidden = { context.state.finishDismiss(context.modal) }, wide = wide, content = content)
}

@Composable
internal fun ModalStatus(state: PhoneUiState, modal: PhoneModal, pending: String = "正在处理…") {
    if (modal.pending) WaitingBox(pending)
    ErrorText(modal.error)
}
