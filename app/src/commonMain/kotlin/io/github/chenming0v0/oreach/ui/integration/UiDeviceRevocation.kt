// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*

/** 确认时固定账号和注册来源，避免排队期间把旧确认用于新账号。 */
data class UiDeviceRevocation(
    val profile: ServerProfile,
    val accountId: String,
    val username: String,
    val instanceId: String,
    val localDeviceId: String,
    val deviceId: String,
    val name: String,
) {
    val key: String get() = SavedDevice(deviceId, name, profile.id).trustKey
    val isLocal: Boolean get() = deviceId == localDeviceId
    val impact: String get() = "将撤销此设备在该账号下的注册与授权会话，再次使用需要重新注册。" +
        if (isLocal) "这是本机设备；撤销后将停止该来源的连接与审批，并暂停自动注册。" else ""
}

internal const val DEVICE_REVOCATION_CHANGED = "设备或来源账号已变化，请关闭后重新选择"

fun UiSnapshot.deviceRevocationTarget(key: String): UiDeviceRevocation? = account.deviceRevocationTarget(key, nowMillis / 1000)

/** 只从真实后端列表解析，收藏和 Tailnet 投影不能授予撤销权限。 */
internal fun AccountState.deviceRevocationTarget(key: String, nowSeconds: Long): UiDeviceRevocation? {
    if (!loaded) return null
    val device = devices.firstOrNull { SavedDevice(it.id, it.name, it.profileId).trustKey == key } ?: return null
    val profile = profiles.firstOrNull { it.id == device.profileId && it.source != IdentitySource.Tailscale } ?: return null
    if (profile.id == TAILSCALE_IDENTITY || profile.id in pausedProfileIds) return null
    val identity = identities.firstOrNull { it.id == profile.id && it.source == profile.source && it.validAt(nowSeconds) } ?: return null
    val control = controls[profile.id] ?: return null
    if (!control.usableAt(nowSeconds) || control.profileId != profile.id || control.source != profile.source ||
        control.origin != profile.url || control.accountId != identity.accountId) return null
    val server = servers[profile.id] ?: return null
    if (!server.devicesSupported || server.notice != null || device !in server.devices) return null
    return UiDeviceRevocation(profile, identity.accountId, identity.username, control.instanceId, control.deviceId, device.id, device.name)
}

/** AccountStore 完成后仍检查真实结果，不能把旧列表或刷新失败当作删除成功。 */
internal fun UiDeviceRevocation.result(account: AccountState): UiResult {
    account.notice?.let { return UiResult.Unavailable(it.message) }
    val removed = if (isLocal) {
        profile.id in account.pausedProfileIds && profile.id !in account.controls && profile.id !in account.servers
    } else {
        val server = account.servers[profile.id]
        server?.notice?.let { return UiResult.Unavailable(it.message) }
        server != null && server.devicesSupported && server.devices.none { it.profileId == profile.id && it.id == deviceId }
    }
    return if (removed) UiResult.Completed(account.message ?: "设备注册已撤销")
        else UiResult.Unavailable("撤销后设备状态尚未确认更新，请刷新设备列表后重试")
}
