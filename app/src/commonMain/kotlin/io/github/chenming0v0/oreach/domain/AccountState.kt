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
    val selected: ServerProfile? get() = profiles.firstOrNull { it.id == selectedId }
    val selectedIdentity: LoginIdentity? get() = identities.firstOrNull { it.id == selectedId && it.validAt(now) }
    val username: String? get() = selectedIdentity?.username
    val accountId: String? get() = selectedIdentity?.accountId
    val hasStoredToken: Boolean get() = selectedId in storedProfileIds
    val displayIdentity: LoginIdentity? get() = IdentitySelection(identities, pinnedIdentityId).displayed(now)
    val devices: List<RemoteDevice> get() = servers.filterKeys { id -> identities.any { it.id == id && it.validAt(now) } }
        .values.flatMap { it.devices }
}
