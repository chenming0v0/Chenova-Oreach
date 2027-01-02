// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.chenming0v0.oreach.domain.SavedDevice
import io.github.chenming0v0.oreach.ui.integration.*

internal fun DesktopModel.openPartner(device: SavedDevice, favorite: Boolean) {
    val current = actions?.state?.value ?: snapshot
    val entries = if (favorite) current.partnerFavorites() else current.recentDevices()
    if (entries.none { it.sameRecord(device) } || current.isOwnedDevice(device)) {
        showToast("设备或账号已变化，请重新选择")
        return
    }
    openAssist(this, device.id, device.profileId)
}

fun openAssist(model: DesktopModel, rawId: String, source: String? = null) {
    val id = rawId.trim()
    val resolved = model.snapshot.resolveAssistSource(id, source)
    resolved.error?.let { model.showToast(it); return }
    model.partnerId = id
    model.openModal(AssistModal(id).apply { bind(model, resolved.owner) })
}

private fun AssistModal.bind(model: DesktopModel, source: AssistOwner?) {
    owner = source
    profileId = source?.profile
    code = model.snapshot.partnerFavorites().firstOrNull { it.id == id && it.profileId == profileId }
        ?.let(model.favoriteCodes::read).orEmpty()
}

@Composable
fun ColumnScope.AssistContent(model: DesktopModel, m: AssistModal) {
    val profile = m.profileId
    val verified = m.stage == "route"
    DialogTitle(when {
        profile == null -> "选择伙伴所在的服务器"
        verified -> "远程控制 · 选择线路"
        else -> "输入设备验证码"
    })
    DialogDesc("设备 ID · ${m.id.chunked(3).joinToString(" ")}")
    if (profile == null) {
        model.snapshot.assistanceProfiles().forEach { identity ->
            DDialogLink(model.snapshot.assistSourceLabel(identity)) {
                val source = model.snapshot.resolveAssistSource(m.id, identity.id)
                m.error = source.error
                m.bind(model, source.owner)
            }
        }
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
            if (selected != null && m.visible && model.snapshot.resolveAssistSource(m.id, profile).owner == m.owner && m.owner != null) {
                val action = UiAction.Assist(profile, m.id, m.code, selected.id, owner = m.owner)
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
                model.submit(m, UiAction.Assist(profile, m.id, m.code, verifyOnly = true, owner = m.owner)) { m.stage = "route" }
            }
        }
    }
}
