// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.permissions

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalNetworkAccessTest {
    @Test
    fun userInitiatedMediaChecksPermissionBeforeConnecting() = runBlocking {
        assertTrue(requiresLocalNetwork("connect", "{}"))
        assertTrue(requiresLocalNetwork("control_plane", """{"op":"assist"}"""))
        for (operation in listOf("control_plane", "tailnet_media")) {
            assertTrue(requiresLocalNetwork(operation, """{"op":"accept","user_confirmed":true}"""))
        }
    }

    @Test
    fun issuingCodesAndManagingRequestsDoNotPromptForNetworkAccess() = runBlocking {
        for (operation in listOf("control_plane", "tailnet_media")) {
            assertFalse(requiresLocalNetwork(operation, """{"op":"join_same_account"}"""))
            assertFalse(requiresLocalNetwork(operation, """{"op":"accept","user_confirmed":false}"""))
        }
        for (op in listOf("issue_assist_code", "verify_assist_code", "register", "status", "reject")) {
            assertFalse(requiresLocalNetwork("control_plane", """{"op":"$op"}"""))
        }
        for (op in listOf("listen", "list", "get", "reject", "cancel", "stop")) {
            assertFalse(requiresLocalNetwork("tailnet_media", """{"op":"$op"}"""))
        }
    }
}
