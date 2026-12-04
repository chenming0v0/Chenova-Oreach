// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

internal fun PhoneUiState.requestDeviceRevocation(key: String) {
    val target = snapshot.deviceRevocationTarget(key)
    if (target == null) { toast("当前设备没有可撤销的账号注册"); return }
    if (modals.any { it is PhoneModal.RevokeDevice && !it.closing && it.target.key == key }) return
    push(PhoneModal.RevokeDevice(target))
}

internal fun PhoneUiState.confirmDeviceRevocation(modal: PhoneModal.RevokeDevice) {
    if (top() !== modal || modal.closing || modal.pending) return
    if (snapshot.deviceRevocationTarget(modal.target.key) != modal.target) {
        modal.error = DEVICE_REVOCATION_CHANGED
        return
    }
    submit(modal, UiAction.RevokeDevice(modal.target, userConfirmed = true)) {
        if (top() === modal) {
            modals.filterIsInstance<PhoneModal.DeviceInfo>().filter { it.deviceId == modal.target.key }.toList().forEach(::finishDismiss)
            if (detailId == modal.target.key) closeDetail()
            toast(snapshot.account.message ?: "设备注册已撤销")
        }
        modal.closing = true
    }
}

@Composable
internal fun RevokeDeviceModal(state: PhoneUiState, modal: PhoneModal.RevokeDevice) {
    val target = modal.target
    val current = state.snapshot.deviceRevocationTarget(target.key) == target
    val c = OreachTheme.colors
    BusinessDialog(onDismiss = state::pop) {
        DialogTitle("删除设备")
        DialogDesc(target.impact)
        DialogBody {
            DialogRow("设备名称", target.name)
            DialogRow("设备 ID", target.deviceId)
            DialogRow("来源服务器", "${target.profile.name} · ${target.profile.url}")
            DialogRow("登录账号", "${target.username} · ${target.accountId}")
            if (!current && !modal.pending && modal.error == null) ErrorText(DEVICE_REVOCATION_CHANGED)
            ModalStatus(state, modal, "正在撤销设备注册…")
        }
        DialogButtons {
            PhoneButton(if (modal.pending) "关闭" else "取消", Modifier.weight(1f), primary = false, onClick = state::pop)
            PhoneButton("确认撤销", Modifier.weight(1f), enabled = current && !modal.pending,
                background = c.poor.copy(alpha = 0.14f), textColor = if (current && !modal.pending) c.poor else c.onSurface3) {
                state.confirmDeviceRevocation(modal)
            }
        }
    }
}
