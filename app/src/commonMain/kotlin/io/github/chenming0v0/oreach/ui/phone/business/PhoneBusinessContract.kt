// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.phone

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import io.github.chenming0v0.oreach.ui.scan.parseScanServerCode

internal fun DeviceMode.uiMode() = if (this == DeviceMode.View) UiSessionMode.View else UiSessionMode.Control

/** 使用真实选中目标及来源；同一设备 ID 在两个 profile 中不能共用候选。 */
internal fun UiSnapshot.phoneRoutesFor(device: SavedDevice): List<ConnectionRoute> {
    if (isLocalDevice(device) || connection.routesBusy || connection.selectedDevice?.sameRecord(device) != true ||
        connection.routeTarget != device.id) return emptyList()
    return connection.routes.routes.filter { route -> route.targetDeviceId == device.id && route.source != RouteSource.Direct &&
        (route.grant == SessionPurpose.RemoteControl.wire || !route.available) &&
        if (route.source == RouteSource.Tailscale) device.profileId == TAILSCALE_IDENTITY else route.profileId == device.profileId }
}

internal fun UiSnapshot.phoneCanConnect(device: SavedDevice, routeId: String?): Boolean =
    !isLocalDevice(device) && connection.selectedDevice?.sameRecord(device) == true &&
        !media.retainsResources && connection.canConnectRoute(device, routeId, nowMillis)

internal fun UiSnapshot.phoneAssistTarget(id: String, profileId: String?): SavedDevice? {
    val identity = orderedIdentities().firstOrNull { it.id == profileId && it.source != IdentitySource.Tailscale } ?: return null
    val target = id.trim().takeIf { it.isNotEmpty() } ?: return null
    val control = account.controls[identity.id]?.takeIf { it.accountId == identity.accountId }
    val candidate = SavedDevice(target, target, identity.id, ownerAccount = control?.accountId, ownerInstance = control?.instanceId)
    if (isOwnedDevice(candidate)) return null
    return savedDevice(candidate.trustKey) ?: candidate
}

internal fun UiAction.clearsPhonePassword(): Boolean = when (this) {
    is UiAction.Login, is UiAction.RegisterAccount, is UiAction.Logout, UiAction.LogoutAll, is UiAction.SaveProfile,
    is UiAction.RemoveProfile, is UiAction.PinIdentity, is UiAction.SelectProfile,
    UiAction.LoginTailscale, is UiAction.LoginTailscaleKey, UiAction.LogoutTailscale -> true
    else -> false
}

internal fun clearPhoneSecrets(modal: PhoneModal) {
    when (modal) {
        is PhoneModal.LoginOfficial -> modal.password = ""
        is PhoneModal.LoginServer -> modal.password = ""
        is PhoneModal.RegisterAccount -> modal.draft.clearSecrets()
        is PhoneModal.LoginTs -> modal.key = ""
        is PhoneModal.AddServer -> modal.pwd = ""
        is PhoneModal.Assist -> { modal.key = ""; modal.code = "" }
        else -> Unit
    }
}

internal fun importPhoneServer(modal: PhoneModal.AddServer, clipboardText: String?): Boolean {
    val code = runCatching { parseScanServerCode(clipboardText.orEmpty()) }.getOrNull()
    if (code == null) { modal.error = "剪贴板中没有完整服务器凭证，请复制部署端的地址和 SHA-256 指纹"; return false }
    modal.url = code.url; modal.fp = code.fingerprint; modal.name = code.name
    modal.certificate = ""; modal.savedProfileId = null; modal.step = 1; modal.error = null
    return true
}

internal fun UiSnapshot.phoneHostCopy(): String? = hostProfile()?.deviceId?.takeIf { it.isNotBlank() }
internal fun UiSnapshot.phoneServerLatency(id: String): String = account.servers[id]?.latency?.let {
    "${it.target.label} · ${it.label(nowMillis)}"
} ?: "到服务器 · 待测速"

internal fun UiSnapshot.phoneSourceLabel(profileId: String?): String =
    if (profileId == TAILSCALE_IDENTITY) "Tailscale"
    else account.profiles.firstOrNull { it.id == profileId }?.name ?: "来源账号不可用"
