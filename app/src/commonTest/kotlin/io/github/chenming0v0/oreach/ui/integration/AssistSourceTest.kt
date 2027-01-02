// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ui.desktop.*
import io.github.chenming0v0.oreach.ui.phone.PhoneUiState
import kotlinx.coroutines.test.runTest
import kotlin.test.*

internal fun multiAccountAssistSnapshot(): UiSnapshot {
    val official = ServerProfile("official", "官方服务器", "https://official.example", source = IdentitySource.Official)
    val home = ServerProfile("home", "家庭服务器", "https://home.example")
    val profiles = listOf(official, home)
    val ts = TailscaleState(initialized = true, loggedIn = true, displayName = "tailnet", selfId = "local-ts")
    val controls = profiles.associate { p -> p.id to ControlProfile(p.id, p.source, p.url, "instance-${p.id}",
        "account-${p.id}", "local", true, 2000, 2000, 2000, 2000, emptyList()) }
    val identities = profiles.map { p -> LoginIdentity(p.id, p.source, p.name, "user-${p.id}", "account-${p.id}", 1, 2000) }
    val own = RemoteDevice("home", "owned", "平板", "android", true, true, 2000, "234567890")
    return UiSnapshot(nowMillis = 1000000, tailscale = ts,
        connection = ConnectionState(phase = LinkPhase.Idle, info = EngineInfo("v", "p", "local", "key", mapOf("direct_udp" to true))),
        account = AccountState(loaded = true, now = 1000, profiles = profiles, controls = controls, selectedId = official.id,
            identities = identities + requireNotNull(ts.identity), servers = mapOf("home" to ServerSnapshot(listOf(own)))),
        library = DeviceLibraryState(listOf(SavedDevice("345678901", "987654321", "home", true, 999000))))
}

class AssistSourceTest {
    private val base = multiAccountAssistSnapshot()
    private val saved = base.library.devices.single()
    private val home = base.account.controls.getValue("home")

    @Test fun unknownNumbersRequireAnUnambiguousService() {
        assertNull(base.resolveAssistSource("111222333").owner)
        assertEquals(home.assistOwner(), base.resolveAssistSource(saved.id).owner)
        assertEquals(home.assistOwner(), base.copy(account = base.account.copy(pinnedIdentityId = "home"))
            .resolveAssistSource("111222333").owner)
        val offline = base.copy(account = base.account.copy(controls = base.account.controls - "home"))
        assertEquals(ASSIST_LOGIN_MESSAGE, offline.resolveAssistSource(saved.id).error)
        assertEquals(ASSIST_LOGIN_MESSAGE, offline.resolveAssistSource(saved.id, "home").error)
        assertEquals(OWN_DEVICE_MESSAGE, base.resolveAssistSource(saved.id, TAILSCALE_IDENTITY).error)
        assertEquals(saved, saved.partnerRecord())
    }

    @Test fun sameNumberIsScopedToItsInstanceAndBareOwnedNumbersAreBlocked() {
        val owned = saved.copy(id = "234567890")
        val other = owned.copy(profileId = "official")
        val snapshot = base.copy(library = DeviceLibraryState(listOf(owned, other)))
        assertEquals(OWN_DEVICE_MESSAGE, snapshot.resolveAssistSource(owned.id).error)
        assertEquals(OWN_DEVICE_MESSAGE, snapshot.resolveAssistSource(owned.id, "home").error)
        assertEquals("official", snapshot.resolveAssistSource(owned.id, "official").owner?.profile)
        assertEquals(listOf(other), snapshot.partnerFavorites())
        assertEquals(listOf(other), snapshot.recentDevices())
        val alias = home.copy(instanceId = "instance-official")
        val shared = snapshot.copy(account = base.account.copy(controls = base.account.controls + ("home" to alias)))
        assertTrue(shared.partnerFavorites().isEmpty())
        assertTrue(shared.recentDevices().isEmpty())
        val duplicate = base.copy(library = DeviceLibraryState(listOf(saved, saved.copy(profileId = "official"))))
        assertNull(duplicate.resolveAssistSource(saved.id).owner)
        assertEquals(home.assistOwner(), duplicate.resolveAssistSource(saved.id, "home").owner)
    }

    @Test fun freshlyIssuedLocalIdIsBlockedBeforeTheNextDeviceRefresh() {
        val issued = base.copy(localAssistIds = mapOf(home.assistOwner() to saved.id))
        assertEquals(OWN_DEVICE_MESSAGE, issued.resolveAssistSource(saved.id).error)
        assertTrue(issued.partnerFavorites().isEmpty())
        assertTrue(issued.recentDevices().isEmpty())
    }

    @Test fun bothLibrariesExcludeLocalAliasesAndKeepSameNumberPartnersScopedToEachService() = runTest {
        val own = saved.copy(id = home.deviceId)
        val ownNode = saved.copy(id = requireNotNull(base.tailscale.selfId), profileId = TAILSCALE_IDENTITY)
        val localNumber = saved.copy(id = "456789012")
        val partner = saved.copy(name = "同名伙伴", ownerAccount = home.accountId, ownerInstance = home.instanceId)
        val official = base.account.controls.getValue("official")
        val other = partner.copy(profileId = official.profileId, ownerAccount = official.accountId,
            ownerInstance = official.instanceId, lastConnectedAt = 999_500L)
        val value = base.copy(localAssistIds = mapOf(home.assistOwner() to localNumber.id),
            library = DeviceLibraryState(listOf(own, ownNode, localNumber, partner, other)))
        val desktop = DesktopModel().apply { applySnapshot(value) }
        val phone = PhoneUiState(this).apply { applySnapshot(value) }
        val favorites = setOf(partner.trustKey, other.trustKey)
        val recent = listOf(other.trustKey, partner.trustKey)
        assertEquals(favorites, desktop.favorites.map { it.id }.toSet())
        assertEquals(favorites, phone.favorites.map { it.id }.toSet())
        assertEquals(recent, desktop.recent.map { it.deviceId })
        assertEquals(recent, phone.recent.map { it.deviceId })
        for (record in listOf(own, ownNode, localNumber)) {
            phone.openPartnerRecord(record, favorites = true)
            phone.openPartnerRecord(record, favorites = false)
        }
        assertNull(phone.top())
    }

    @Test fun staleRecordsNeverReuseTheSameProfileAfterReplacement() {
        val record = saved.copy(ownerInstance = home.instanceId, ownerAccount = home.accountId)
        val snapshot = base.copy(library = DeviceLibraryState(listOf(record)))
        assertEquals(listOf(record), snapshot.partnerFavorites())
        for (changed in listOf(home.copy(instanceId = "replacement"), home.copy(accountId = "replacement"))) {
            val switched = snapshot.copy(account = base.account.copy(controls = base.account.controls + ("home" to changed)))
            assertTrue(switched.partnerFavorites().isEmpty())
            assertTrue(switched.recentDevices().isEmpty())
            assertEquals(ASSIST_LOGIN_MESSAGE, switched.resolveAssistSource(saved.id).error)
        }
    }

    @Test fun changingAccountOrInstanceClearsBothForms() = runTest {
        for (changed in listOf(home.copy(instanceId = "replacement"), home.copy(accountId = "replacement"))) {
            val desktop = DesktopModel().apply { applySnapshot(base) }
            val phone = PhoneUiState(this).apply { applySnapshot(base) }
            openAssist(desktop, saved.id, "home")
            val form = assertIs<AssistModal>(desktop.modals.single())
            val mobile = phone.startAssistLookup(saved.id, "home")
            form.code = "Example42"
            mobile.code = form.code
            val switched = base.copy(account = base.account.copy(controls = base.account.controls + ("home" to changed)))
            desktop.applySnapshot(switched)
            phone.applySnapshot(switched)
            assertFalse(form.visible)
            assertNull(phone.top())
            assertEquals("", form.code)
            assertEquals("", mobile.code)
        }
    }
}
