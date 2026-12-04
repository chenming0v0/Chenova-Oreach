// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class IdentitySelectionTest {
    private val official = LoginIdentity("official", IdentitySource.Official, "官方", "alice", "a", 100)
    private val self = LoginIdentity("self", IdentitySource.SelfHosted, "家里", "bob", "b", 200)
    private val ts = LoginIdentity("ts", IdentitySource.Tailscale, "Tailnet", "carol@example.test", "c", 300)

    @Test fun priorityIsOfficialThenSelfHostedThenTailscale() {
        assertNull(IdentitySelection().displayed(1))
        assertEquals(official, IdentitySelection(listOf(ts, self, official)).displayed(1))
        assertEquals(self, IdentitySelection(listOf(ts, self)).displayed(1))
        assertEquals(ts, IdentitySelection(listOf(ts)).displayed(1))
    }
    @Test fun mostRecentLoginWinsWithinSource() {
        val later = self.copy(id = "second", lastLoginAt = 999)
        assertEquals(later, IdentitySelection(listOf(self, later, ts)).displayed(1))
    }
    @Test fun manualPinExpiresAndDoesNotReturnAfterReauthentication() {
        val expiring = ts.copy(expiresAt = 10)
        val pinned = IdentitySelection(listOf(official, self, expiring), ts.id)
        assertEquals(ts.id, pinned.displayed(9)?.id)
        val expired = pinned.reconciled(10)
        assertNull(expired.pinnedId)
        assertEquals(official, expired.displayed(10))
        assertEquals(official, expired.copy(identities = listOf(official, ts)).displayed(11))
    }
    @Test fun signedOutOrUnverifiedIdentityNeverAppearsAsLoggedIn() {
        val identities = listOf(official.copy(status = IdentityStatus.Unverified), self.copy(status = IdentityStatus.SignedOut), ts)
        assertEquals(ts, IdentitySelection(identities, self.id).reconciled(1).displayed(1))
    }
    @Test fun accountStateUsesPriorityAndValidManualOverrideForMineDisplay() {
        val identities = listOf(ts, self, official)
        assertNull(AccountState(now = 100).displayIdentity)
        assertEquals(official, AccountState(now = 100, identities = identities).displayIdentity)
        assertEquals(self, AccountState(now = 100, identities = identities, pinnedIdentityId = self.id).displayIdentity)
        assertEquals(self, AccountState(now = 100,
            identities = identities.map { if (it.id == official.id) it.copy(expiresAt = 100) else it },
            pinnedIdentityId = official.id).displayIdentity)
        assertNull(AccountState(now = 100, identities = listOf(
            ts.copy(status = IdentityStatus.SignedOut), self.copy(status = IdentityStatus.Unverified),
        )).displayIdentity)
    }
}
