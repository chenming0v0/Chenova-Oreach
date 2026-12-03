// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RegistrationValidationTest {
    @Test
    fun acceptsTenCharactersSymbolsWithoutDigitsAndUnicodeLengths() {
        for (password in listOf("Abcdefghi!", "Abcdefghi.", "Ab!" + "x".repeat(125), "Ab!" + "😀".repeat(7), " Abcdefg! ")) {
            assertNull(registrationInputError(" alice ", password))
        }
    }

    @Test
    fun reportsTheInvalidFieldOrMissingCharacterClass() {
        assertEquals("registration_username", registrationInputError("辰林", "Abcdefghi!"))
        assertEquals("registration_password_length", registrationInputError("alice", "Abcdefgh!"))
        assertEquals("registration_password_length", registrationInputError("alice", "Ab!" + "x".repeat(126)))
        assertEquals("registration_password_uppercase", registrationInputError("alice", "abcdefghi!"))
        assertEquals("registration_password_lowercase", registrationInputError("alice", "ABCDEFGHI!"))
        for (password in listOf("Abcdefghij", "Abcdefghi ", "Abcdefghi。")) {
            assertEquals("registration_password_symbol", registrationInputError("alice", password))
        }
    }
}
