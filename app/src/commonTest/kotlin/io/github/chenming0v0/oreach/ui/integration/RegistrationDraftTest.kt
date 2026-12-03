// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui.integration

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class RegistrationDraftTest {
    @Test
    fun localValidationExplainsTheFailureAndKeepsDraftForCorrection() {
        val draft = RegistrationDraft().apply {
            username = "alice"
            password = "Abcdefgh!"
            inviteCode = "private-invite-code"
        }
        assertEquals("密码须为 10–128 位。", draft.validationError())
        assertEquals("Abcdefgh!", draft.password)
        assertEquals("private-invite-code", draft.inviteCode)
        draft.password = "Abcdefghi!"
        assertNull(draft.validationError())
        assertEquals("Abcdefghi!", draft.takeAction("profile-a").password)
        assertEquals("", draft.password)
        assertEquals("", draft.inviteCode)
    }

    @Test
    fun submittingRegistrationClearsSecretsAndKeepsUsernameForLogin() {
        val draft = RegistrationDraft().apply {
            username = " alice "
            password = "private-password-12"
            inviteCode = "private-invite-code"
        }
        val action = assertIs<UiAction.RegisterAccount>(draft.takeAction("profile-a"))
        assertEquals("profile-a", action.profileId)
        assertEquals("alice", action.username)
        assertEquals("private-password-12", action.password)
        assertEquals("private-invite-code", action.inviteCode)
        assertEquals("alice", draft.username)
        assertEquals("", draft.password)
        assertEquals("", draft.inviteCode)
    }

    @Test
    fun retryAfterFailureKeepsNormalizedUsernameAndClearsNewSecrets() {
        val draft = RegistrationDraft().apply {
            username = " alice "
            password = "first-password-12"
            inviteCode = "first-invite-code"
        }
        draft.takeAction("profile-a")
        assertEquals("alice", draft.username)
        assertEquals("", draft.password)
        assertEquals("", draft.inviteCode)

        draft.password = "retry-password-12"
        draft.inviteCode = "retry-invite-code"
        val retry = assertIs<UiAction.RegisterAccount>(draft.takeAction("profile-a"))
        assertEquals("alice", retry.username)
        assertEquals("retry-password-12", retry.password)
        assertEquals("retry-invite-code", retry.inviteCode)
        assertEquals("alice", draft.username)
        assertEquals("", draft.password)
        assertEquals("", draft.inviteCode)
    }
}
