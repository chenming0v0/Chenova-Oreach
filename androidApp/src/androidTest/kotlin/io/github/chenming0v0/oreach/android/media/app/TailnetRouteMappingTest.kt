// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.app

import io.github.chenming0v0.oreach.android.media.androidBinding
import io.github.chenming0v0.oreach.domain.*
import io.github.chenming0v0.oreach.ffi.PlatformMediaRole
import org.junit.Assert.*
import org.junit.Test

class TailnetRouteMappingTest {
    @Test fun tailnetKeepsStablePeerAndRejectsMixedIdentitySources() {
        val auth = MediaAuthorization("route", "", "session", "stable-peer", "", MediaRole.Host,
            ULong.MAX_VALUE, 99, MediaAuthorizationSource.Tailscale,
            TailnetMediaIdentity("runtime", 0u, "100.64.0.1", "100.64.0.2", "partner"))
        val value = auth.androidBinding()
        assertEquals(auth.peerDeviceId, value.peerDeviceId)
        assertEquals(ULong.MAX_VALUE, value.generation)
        assertEquals(PlatformMediaRole.HOST, value.role)
        assertEquals("", value.profileId); assertEquals("", value.peerPublicKey)
        for (wrong in listOf(auth.copy(profileId = "profile"), auth.copy(peerPublicKey = "key"),
            auth.copy(source = MediaAuthorizationSource.ControlPlane), auth.copy(tailnet = null))) {
            assertTrue(runCatching { wrong.androidBinding() }.isFailure)
        }
    }
}
