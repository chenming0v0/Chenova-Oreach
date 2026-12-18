// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.chenming0v0.oreach.ui.integration.*

fun openAssist(model: DesktopModel, rawId: String) {
    val id = rawId.trim()
    if (!id.matches(Regex("[0-9]{9}"))) { model.showToast("请填写伙伴的设备 ID"); return }
    model.partnerId = id
    val profiles = model.snapshot.assistanceProfiles()
    model.openModal(AssistModal(id).apply {
        profileId = model.assistProfileId ?: profiles.firstOrNull()?.id
        model.snapshot.partnerFavorites().firstOrNull { it.id == id && it.profileId == profileId }?.let {
            code = model.favoriteCodes.read(it)
        }
    })
}

@Composable
fun ColumnScope.AssistContent(model: DesktopModel, m: AssistModal) {
    val profile = m.profileId
    val verified = m.stage == "route"
    DialogTitle(if (verified) "远程控制 · 选择线路" else "输入设备验证码")
    DialogDesc("设备 ID · ${m.id.chunked(3).joinToString(" ")}")
    if (profile == null) {
        DialogDesc("请先登录伙伴所在的服务器")
        return
    }
    if (verified) {
        val routes = model.snapshot.assistRoutes(profile)
        val selected = routes.firstOrNull { it.key == (m.pick ?: "direct") }
        DDialogBody {
            routes.forEachIndexed { index, route ->
                val source = if (route.id == "tailscale") "ts" else if (route.id == null) model.snapshot.sourceKey(profile) else "server"
                val line = DesktopLine(route.key, route.label, route.description, null, source, source, true, latencyLabel = "")
                DeviceLineRow(model, line, route == selected, fastest = false, entryIndex = index) { m.pick = route.key }
            }
        }
        DesktopRouteButtons(selected != null && !m.busy && model.snapshot.connection.canStart, model::closeModal) {
            if (selected != null && m.visible) {
                val action = UiAction.Assist(profile, m.id, m.code, selected.id)
                model.dismiss(m)
                model.perform(action)
            }
        }
    } else {
        DialogField("设备验证码", m.code, { if (!m.busy) m.code = it.trim().take(16) },
            "请输入设备验证码", password = true)
        BtnRow {
            DSecondaryButton("取消", Modifier.weight(1f)) { model.closeModal() }
            DPrimaryButton("验证", Modifier.weight(1f), enabled = !m.busy && io.github.chenming0v0.oreach.domain.validAssistCode(m.code)) {
                model.submit(m, UiAction.Assist(profile, m.id, m.code, verifyOnly = true)) { m.stage = "route" }
            }
        }
    }
}
