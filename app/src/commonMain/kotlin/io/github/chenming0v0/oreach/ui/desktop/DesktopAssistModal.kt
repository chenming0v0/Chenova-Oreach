// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.chenming0v0.oreach.domain.SavedDevice
import io.github.chenming0v0.oreach.ui.integration.orderedIdentities
import io.github.chenming0v0.oreach.domain.IdentitySource

fun openAssist(model: DesktopModel, rawId: String) {
    val id = rawId.trim()
    if (id.isEmpty()) { model.showToast("请填写伙伴的设备 ID"); return }
    model.partnerId = id
    val profiles = model.snapshot.orderedIdentities().filter { it.source != IdentitySource.Tailscale }
    model.openModal(AssistModal(id).apply {
        profileId = profiles.firstOrNull { it.id == model.assistProfileId }?.id ?: profiles.firstOrNull()?.id
    })
}

@Composable
fun AssistContent(model: DesktopModel, m: AssistModal) {
    DialogTitle("查找伙伴设备")
    DialogDesc(m.id)
    ProfileChoice(model, m.profileId, includeTailnet = false) { m.profileId = it }
    DialogDesc("连接需由伙伴在设备上批准。")
    BtnRow {
        DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() }
        DPrimaryButton("查找线路", Modifier.weight(1f)) {
            val profile = m.profileId
            if (model.snapshot.orderedIdentities().none { it.id == profile && it.source != IdentitySource.Tailscale }) m.error = "请选择已登录的服务器账号"
            else {
                model.assistProfileId = profile
                val device = SavedDevice(m.id, m.id, profile)
                model.dismiss(m)
                model.openModal(ConnectRouteModal(device.trustKey, "control", null, device))
            }
        }
    }
}
