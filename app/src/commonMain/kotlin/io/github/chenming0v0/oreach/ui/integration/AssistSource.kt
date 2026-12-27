// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*

internal const val OWN_DEVICE_MESSAGE = "名下设备请在我的设备中连接"
internal const val ASSIST_LOGIN_MESSAGE = "请先登录伙伴所在的服务器"

/** 收藏和历史已经明确指定服务，失效后禁止回退到其他服务。 */
internal data class AssistSource(val owner: AssistOwner? = null, val error: String? = null)

internal fun UiSnapshot.resolveAssistSource(id: String, explicit: String? = null): AssistSource {
    if (!id.matches(Regex("[0-9]{9}"))) return AssistSource(error = "请输入九位设备 ID")
    val available = assistanceProfiles().map { it.id }
    val records = library.devices.filter { it.id == id && (it.favorite || it.lastConnectedAt != null) }
    val known = records.mapNotNull { it.profileId }.distinct()
    if (explicit == null && records.isNotEmpty() && known.isEmpty()) return AssistSource(error = ASSIST_LOGIN_MESSAGE)
    val profile = when {
        explicit != null -> explicit
        known.size == 1 -> known.single()
        known.size > 1 -> null
        else -> account.pinnedIdentityId?.takeIf { it in available }
            ?: available.singleOrNull()
    }
    if (isOwnedDevice(SavedDevice(id, "", explicit))) return AssistSource(error = OWN_DEVICE_MESSAGE)
    if (available.isEmpty()) return AssistSource(error = ASSIST_LOGIN_MESSAGE)
    if (profile == null) return AssistSource()
    if (profile !in available) return AssistSource(error = ASSIST_LOGIN_MESSAGE)
    val bound = records.filter { it.profileId == profile }
    if (bound.isNotEmpty() && bound.none { matchesPartnerOwner(it) }) return AssistSource(error = ASSIST_LOGIN_MESSAGE)
    return AssistSource(account.controls.getValue(profile).assistOwner())
}

internal fun UiSnapshot.matchesPartnerOwner(device: SavedDevice): Boolean {
    if (device.ownerAccount == null && device.ownerInstance == null) return true
    val control = account.controls[device.profileId] ?: return false
    return control.accountId == device.ownerAccount && control.instanceId == device.ownerInstance &&
        account.identities.any { it.id == device.profileId && it.accountId == device.ownerAccount && it.validAt(nowMillis / 1000) }
}

internal fun UiSnapshot.assistSourceLabel(identity: LoginIdentity): String {
    val origin = account.profiles.firstOrNull { it.id == identity.id }?.url?.removePrefix("https://")
    return if (origin == null) identity.sourceName else "${identity.sourceName} · $origin"
}
