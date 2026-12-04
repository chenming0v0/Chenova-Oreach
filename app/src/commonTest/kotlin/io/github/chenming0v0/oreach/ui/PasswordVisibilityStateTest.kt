// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.ui

import io.github.chenming0v0.oreach.domain.PasswordDisplayResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PasswordVisibilityStateTest {
    @Test
    fun passwordIsHiddenUntilRequestedAndHideDropsTheRevealedValue() {
        val initial = PasswordVisibilityState("profile-a")
        assertFalse(initial.isRevealed)
        assertNull(initial.result)

        val pending = initial.beginReveal()
        assertTrue(pending.isRevealed)
        assertNull(pending.result)
        val revealed = pending.finishReveal("profile-a", PasswordDisplayResult.Saved("memory-only-secret"))
        assertEquals("memory-only-secret", (revealed.result as PasswordDisplayResult.Saved).value)
        assertFalse(revealed.result.toString().contains("memory-only-secret"))

        val hidden = revealed.hide()
        assertFalse(hidden.isRevealed)
        assertNull(hidden.result)
    }

    @Test
    fun identityChangeResetsVisibilityAndRejectsLateResult() {
        val visible = PasswordVisibilityState("profile-a").beginReveal()
            .finishReveal("profile-a", PasswordDisplayResult.Saved("memory-only-secret"))
        val changed = visible.forIdentity("profile-b")
        assertEquals("profile-b", changed.identityId)
        assertFalse(changed.isRevealed)
        assertNull(changed.result)
        assertEquals(changed, changed.finishReveal("profile-a", PasswordDisplayResult.Saved("stale-secret")))
    }
}
