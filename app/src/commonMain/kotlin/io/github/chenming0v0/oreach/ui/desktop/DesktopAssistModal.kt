// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.chenming0v0.oreach.domain.SavedDevice
import io.github.chenming0v0.oreach.ui.integration.orderedIdentities

fun openAssist(model: DesktopModel, rawId: String) {
    val id = rawId.trim()
    if (id.isEmpty()) { model.showToast("请填写伙伴的设备 ID"); return }
    model.partnerId = id
    model.openModal(AssistModal(id))
}

@Composable
fun AssistContent(model: DesktopModel, m: AssistModal) {
    DialogTitle("查找伙伴设备")
    DialogDesc(m.id)
    ProfileChoice(model, m.profileId) { m.profileId = it }
    DialogDesc("连接需由伙伴在设备上明确批准；验证码连接暂未接入")
    BtnRow {
        DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() }
        DPrimaryButton("查找线路", Modifier.weight(1f)) {
            val profile = m.profileId
            if (model.snapshot.orderedIdentities().none { it.id == profile }) m.error = "请选择已登录账号"
            else {
                val device = SavedDevice(m.id, m.id, profile)
                model.dismiss(m)
                model.openModal(ConnectRouteModal(device.trustKey, "control", null, device))
            }
        }
    }
}
