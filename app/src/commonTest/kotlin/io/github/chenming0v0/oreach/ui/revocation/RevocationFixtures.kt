// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.revocation

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.integration.*
import kotlinx.coroutines.flow.MutableStateFlow

internal fun revocationSnapshot(): UiSnapshot {
    val profiles = listOf(ServerProfile("a", "甲", "https://a.example"), ServerProfile("b", "乙", "https://b.example"))
    return UiSnapshot(nowMillis = 1_000_000, account = AccountState(loaded = true, now = 1000, profiles = profiles,
        identities = profiles.map { LoginIdentity(it.id, it.source, it.name, "user-${it.id}", "account-${it.id}", 10, 2000) },
        controls = profiles.associate { it.id to ControlProfile(it.id, it.source, it.url, "instance-${it.id}", "account-${it.id}",
            "local", true, 2000, 1100, 1100, 1100, emptyList()) },
        servers = profiles.associate { profile -> profile.id to ServerSnapshot(devicesSupported = true, devices = listOf(
            RemoteDevice(profile.id, "same", "同名设备", "windows", true, true, 2000),
            RemoteDevice(profile.id, "local", "本机", "windows", true, true, 2000))) }))
}

internal fun UiSnapshot.afterRevocation(target: UiDeviceRevocation): UiSnapshot = copy(account = account.copy(
    servers = account.servers + (target.profile.id to account.servers.getValue(target.profile.id).copy(
        devices = account.servers.getValue(target.profile.id).devices.filterNot { it.id == target.deviceId })),
    message = "服务器已确认撤销此设备。"))

internal val revocationKey: String = SavedDevice("same", "", "a").trustKey

internal class RevocationActions(initial: UiSnapshot = revocationSnapshot()) : UiActions {
    override val state = MutableStateFlow(initial)
    val calls = mutableListOf<UiAction>()
    var reply: suspend (UiAction) -> UiResult = { UiResult.Unavailable("网络失败，请重试") }
    override suspend fun dispatch(action: UiAction): UiResult { calls += action; return reply(action) }
}
