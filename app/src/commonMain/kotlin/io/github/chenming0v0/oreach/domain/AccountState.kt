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
    fun routeAllowed(id: String?, at: Long) = identities.any { it.id == id && it.validAt(at) } &&
        servers[id]?.notice?.code != "account_offline"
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
