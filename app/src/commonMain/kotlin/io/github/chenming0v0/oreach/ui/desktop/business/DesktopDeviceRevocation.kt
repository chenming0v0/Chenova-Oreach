// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.theme.OreachTheme

internal fun DesktopModel.requestDeviceRevocation(key: String) {
    val target = snapshot.deviceRevocationTarget(key)
    if (target == null) { showToast("当前设备没有可撤销的账号注册"); return }
    if (modals.any { it is RevokeDeviceModal && it.visible && it.target.key == key }) return
    openModal(RevokeDeviceModal(target))
}

internal fun DesktopModel.confirmDeviceRevocation(modal: RevokeDeviceModal) {
    if (modals.lastOrNull() !== modal || !modal.visible || modal.busy) return
    if (snapshot.deviceRevocationTarget(modal.target.key) != modal.target) {
        modal.error = DEVICE_REVOCATION_CHANGED
        return
    }
    submit(modal, UiAction.RevokeDevice(modal.target, userConfirmed = true)) {
        if (modals.lastOrNull() === modal) {
            modals.filterIsInstance<DeviceInfoModal>().filter { it.deviceId == modal.target.key }.forEach { dismiss(it) }
            if ((view as? DesktopView.Device)?.id == modal.target.key) view = DesktopView.All
            showToast(snapshot.account.message ?: "设备注册已撤销")
        }
        dismiss(modal)
    }
}

@Composable
internal fun RevokeDeviceContent(model: DesktopModel, modal: RevokeDeviceModal) {
    val target = modal.target
    val current = model.snapshot.deviceRevocationTarget(target.key) == target
    DialogTitle("删除设备")
    DialogDesc(target.impact)
    DialogRow("设备名称", target.name)
    CopyValue(model, "设备 ID", target.deviceId)
    DialogRow("来源服务器", "${target.profile.name} · ${target.profile.url}")
    DialogRow("登录账号", "${target.username} · ${target.accountId}")
    if (!current && !modal.busy && modal.error == null) ErrText(DEVICE_REVOCATION_CHANGED)
    BtnRow {
        DSecondaryButton(if (modal.busy) "关闭" else "取消", Modifier.weight(1f)) { model.dismiss(modal) }
        val enabled = current && !modal.busy
        val c = OreachTheme.colors
        Box(Modifier.weight(1f).height(50.dp).clip(RoundedCornerShape(16.dp))
            .background(c.poor.copy(alpha = 0.14f)).clickable(enabled = enabled) { model.confirmDeviceRevocation(modal) },
            contentAlignment = Alignment.Center) {
            DTxt(if (modal.busy) "正在撤销…" else "确认撤销", color = if (enabled) c.poor else c.onSurface3,
                size = 16.sp, weight = FontWeight.Medium)
        }
    }
}
