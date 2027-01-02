// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlin.time.Clock

enum class RegistrationMode { Open, Invite, Closed, Unavailable }

data class AccountState(
    val localDevice: LocalDevice? = null,
    val pausedProfileIds: Set<String> = emptySet(),
    val controls: Map<String, ControlProfile> = emptyMap(),
    val profiles: List<ServerProfile> = emptyList(),
    val selectedId: String? = null,
    val identities: List<LoginIdentity> = emptyList(),
    val pinnedIdentityId: String? = null,
    val storedProfileIds: Set<String> = emptySet(),
    val servers: Map<String, ServerSnapshot> = emptyMap(),
    val registrationModes: Map<String, RegistrationMode> = emptyMap(),
    val now: Long = Clock.System.now().epochSeconds,
    val loaded: Boolean = false,
    val busy: Boolean = false,
    val notice: Notice? = null,
    val message: String? = null,
    val identityMessage: String? = null,
    val passwordDisplayRevision: Long = 0L,
) {
    /** 账号设备与 TS 节点各自核对身份。只有未指定来源的手动请求同时查两个域。 */
    internal fun isLocalTarget(device: SavedDevice, info: EngineInfo?, tailscale: TailscaleState): Boolean {
        fun localOrnova(id: String) = id == info?.deviceId || controls.values.any {
            it.deviceId == id && (it.registered || it.profileId == device.profileId)
        }
        if (device.profileId != TAILSCALE_IDENTITY) {
            if (localOrnova(device.id)) return true
            // 九位协助编号仅在签发它的服务实例内唯一。账号设备 ID 才能跨服务器比对。
            if (device.id.length == 9 && device.id.all { it in '0'..'9' }) {
                val instance = device.ownerInstance ?: controls[device.profileId]?.instanceId
                for (owner in controls.values) {
                    if (instance != null && owner.instanceId != instance) continue
                    if (servers[owner.profileId]?.devices?.any {
                            it.profileId == owner.profileId && it.id == owner.deviceId && it.assistId == device.id
                        } == true) return true
                }
            }
            if (device.profileId != null) return false
        }
        return device.id == tailscale.selfId || tailscale.peers.any { peer ->
            peer.id == device.id && (tailscale.isSelfPeer(peer) || tailscale.verifiedDeviceId(peer)?.let(::localOrnova) == true)
        }
    }

    internal fun needsBackgroundRecovery(at: Long): Boolean = storedProfileIds.any { id ->
        val identity = identities.firstOrNull { it.id == id }
        val persistent = identity?.renewable == true || profiles.any { it.id == id && it.source == IdentitySource.Official }
        persistent && (identity == null || identity.status == IdentityStatus.Offline ||
            identity.status == IdentityStatus.Unverified || !identity.validAt(at))
    }
    fun routeAllowed(id: String?, at: Long): Boolean {
        val identity = identities.singleOrNull { it.id == id && it.validAt(at) } ?: return false
        val control = controls[id]
        return id !in pausedProfileIds && servers[id]?.notice?.code != "account_offline" &&
            (control == null || (control.profileId == id && control.accountId == identity.accountId && control.source == identity.source))
    }
    val officialIdentity get() = identities.firstOrNull { it.source == IdentitySource.Official && it.rememberedAt(now) }
    val officialStored get() = profiles.any { it.source == IdentitySource.Official && it.id in storedProfileIds }
    val officialStatus: String? get() {
        val profile = profiles.firstOrNull { it.source == IdentitySource.Official && it.id in storedProfileIds } ?: return null
        return when {
            officialIdentity?.status == IdentityStatus.Offline -> "暂时离线"
            servers[profile.id]?.notice?.code in setOf("account_offline", "timeout", "unavailable", "io", "rate_limited") -> "暂时离线"
            officialIdentity?.validAt(now) != true -> "正在验证"
            else -> null
        }
    }
    val selected: ServerProfile? get() = profiles.firstOrNull { it.id == selectedId }
    val selectedIdentity: LoginIdentity? get() = identities.firstOrNull { it.id == selectedId && it.rememberedAt(now) }
    val username: String? get() = selectedIdentity?.username
    val accountId: String? get() = selectedIdentity?.accountId
    val hasStoredToken: Boolean get() = selectedId in storedProfileIds
    val displayIdentity: LoginIdentity? get() = IdentitySelection(identities, pinnedIdentityId).displayed(now)
    val devices: List<RemoteDevice> get() = servers.filterKeys { id -> identities.any { it.id == id && it.rememberedAt(now) } }
        .values.flatMap { it.devices }
}
