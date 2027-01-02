// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.unit.dp
import io.github.chenming0v0.oreach.ui.session.PreconnectStreamConfiguration
import io.github.chenming0v0.oreach.ui.theme.LocalPrototypeMotion
import io.github.chenming0v0.oreach.ui.theme.OreachMotion

@Composable
internal fun PhoneSettingsHost(state: PhoneUiState, settings: PhoneModal.Settings) {
    key(settings) {
        val pages = rememberSaveableStateHolder()
        Box(Modifier.fillMaxSize().clipToBounds()) {
            when (val top = state.top()) {
                is PhoneModal.Privileges -> SettingsPageEnter(top) { PhonePrivilegePage(state, top) }
                is PhoneModal.Scan -> PhoneScanPage(state, top)
                else -> {
                    val childDialog = top !== settings
                    // Child dialogs dim the Settings page, not the underlying tab. Settings also
                    // keeps its scroll position when a fullscreen child temporarily replaces it.
                    val inactive = if (childDialog) Modifier
                        .clearAndSetSemantics { hideFromAccessibility() }
                        .onPreviewKeyEvent {
                            it.key == Key.Enter || it.key == Key.NumPadEnter || it.key == Key.Spacebar ||
                                it.key == Key.DirectionCenter
                        }
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                            }
                        }
                    else Modifier
                    pages.SaveableStateProvider("settings") {
                        SettingsPageEnter(settings, inactive) { PhoneSettingsPage(state, settings) }
                    }
                    if (childDialog) PhoneModalHost(state)
                }
            }
        }
    }
}

@Composable
private fun SettingsPageEnter(page: PhoneModal, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val reduced = LocalPrototypeMotion.current.reduced
    val progress = remember(page) { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(progress, reduced) {
        if (reduced) progress.snapTo(1f)
        else progress.animateTo(1f, tween(320, easing = OreachMotion.spring))
    }
    Box(modifier.fillMaxSize().graphicsLayer {
        if (!reduced) {
            alpha = progress.value.coerceIn(0f, 1f)
            translationX = 28.dp.toPx() * (1f - progress.value)
        }
    }) { content() }
}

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
        is PhoneModal.Settings -> PhoneSettingsHost(state, modal)
        is PhoneModal.Privileges -> PhonePrivilegePage(state, modal)
        is PhoneModal.Licenses -> LicensesModal(state)
        is PhoneModal.HowAdd -> HowAddModal(state)
        is PhoneModal.Scan -> Unit
    }
}
