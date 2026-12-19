// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.ui.session.PreconnectStreamConfiguration

@Composable
fun PhoneModalHost(state: PhoneUiState) {
    val top = state.top() ?: return
    state.modals.filter { it === top || it.closing }.toList().forEach { modal ->
        key(modal) {
            CompositionLocalProvider(LocalPhoneModal provides PhoneModalContext(state, modal),
                LocalPhoneGuideTargets provides if (modal.closing) null else LocalPhoneGuideTargets.current) {
                PhoneModalContent(state, modal)
            }
        }
    }
}

@Composable
private fun PhoneModalContent(state: PhoneUiState, modal: PhoneModal) {
    if (modal is PhoneModal.Scan) {
        if (modal.closing) LaunchedEffect(modal) { state.finishDismiss(modal) }
        else PhoneScanPage(state, modal)
        return
    }
    when (modal) {
        is PhoneModal.LoginPick -> LoginPickModal(state)
        is PhoneModal.LoginOfficial -> LoginOfficialModal(state, modal)
        is PhoneModal.OfficialDetail -> OfficialDetailModal(state)
        is PhoneModal.LoginTs -> LoginTsModal(state, modal)
        is PhoneModal.TsDetail -> TsDetailModal(state)
        is PhoneModal.AddServer -> AddServerModal(state, modal)
        is PhoneModal.LoginServer -> LoginServerModal(state, modal)
        is PhoneModal.RegisterAccount -> RegisterAccountModal(state, modal)
        is PhoneModal.ServerDetail -> ServerDetailModal(state, modal)
        is PhoneModal.Account -> AccountModal(state)
        is PhoneModal.DisplayPick -> DisplayPickModal(state)
        is PhoneModal.FilterPick -> FilterPickModal(state)
        is PhoneModal.RoutePick -> RoutePickModal(state, modal)
        is PhoneModal.ConnectRoute -> ConnectRouteModal(state, modal)
        is PhoneModal.StreamSettings -> BusinessDialog(onDismiss = state::pop) {
            val editor = remember(modal) { state.preconnectStreamConfiguration(modal.device, inspectCurrentAttempt = true) }
            DialogTitle("画质设置")
            DialogDesc("${modal.device.name} · 下次连接生效", bottomPadding = 0.dp)
            DialogBody { PreconnectStreamConfiguration(editor, phone = true) }
            DialogButtons {
                PhoneButton("恢复默认", Modifier.weight(1f), primary = false, enabled = editor.canEdit, onClick = editor::restoreDefaults)
                PhoneButton("完成", Modifier.weight(1f), enabled = !editor.busy, onClick = state::pop)
            }
        }
        is PhoneModal.DeviceInfo -> DeviceInfoModal(state, modal)
        is PhoneModal.RenameDevice -> RenameDeviceModal(state, modal)
        is PhoneModal.RevokeDevice -> RevokeDeviceModal(state, modal)
        is PhoneModal.Connect -> ConnectModal(state, modal)
        is PhoneModal.Assist -> AssistModal(state, modal)
        is PhoneModal.Recent -> RecentModal(state)
        is PhoneModal.Favorites -> FavoritesModal(state)
        is PhoneModal.Settings -> SettingsModal(state)
        is PhoneModal.Privileges -> PhonePrivilegePage(state, modal)
        is PhoneModal.Licenses -> LicensesModal(state)
        is PhoneModal.HowAdd -> HowAddModal(state)
        is PhoneModal.Scan -> Unit
    }
}
