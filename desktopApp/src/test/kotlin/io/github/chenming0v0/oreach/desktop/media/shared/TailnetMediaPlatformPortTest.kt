// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.desktop.media.shared

import io.github.chenming0v0.oreach.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class TailnetMediaPlatformPortTest {
    private val identity = TailnetMediaIdentity("runtime", 0u, "100.64.0.1", "100.64.0.2", "partner")
    @Test fun stablePeerNeedsNoOrnovaProfileOrPublicKeyAndSurfacePrecedesTarget() = runTest {
        val f = SharedMediaFixture(this)
        val auth = f.auth.copy(profileId = "", peerPublicKey = "", peerDeviceId = "stable-tailnet-peer",
            source = MediaAuthorizationSource.Tailscale, tailnet = identity)
        assertFailsWith<IllegalStateException> { auth.copy(source = MediaAuthorizationSource.ControlPlane).binding() }
        assertFailsWith<IllegalStateException> { auth.copy(peerPublicKey = "forged-key").binding() }
        val binding = auth.binding()
        assertEquals("", binding.profileId); assertEquals("", binding.peerPublicKey)
        assertEquals(auth.peerDeviceId, binding.peerDeviceId)
        f.port.load()
        assertEquals(f.accepted, f.port.start(auth))
        assertEquals(auth, f.backend.currentAuth)
        assertTrue(f.calls.indexOf("surface-ready") < f.calls.indexOf("start:17:31"))
        f.backend.releaseBusy = true
        assertFailsWith<IllegalStateException> { f.port.release(auth) }
        assertFalse(f.surface.disposed)
        assertFailsWith<IllegalStateException> { f.port.start(auth.copy(routeId = "next-route")) }
        f.backend.releaseBusy = false
        f.port.release(auth)
        assertTrue(f.surface.disposed)
    }
    @Test fun tailnetHostCancellationDuringRouteWaitKeepsLateHandleForRelease() = runTest {
        val f = SharedMediaFixture(this)
        val auth = f.auth.copy(profileId = "", peerPublicKey = "", role = MediaRole.Host,
            source = MediaAuthorizationSource.Tailscale, tailnet = identity)
        f.backend.takeoverGate = CompletableDeferred()
        f.port.load()
        val start = backgroundScope.async { runCatching { f.port.start(auth) } }
        runCurrent()
        f.port.interrupt(auth)
        f.backend.takeoverGate!!.complete(Unit)
        assertTrue(start.await().isFailure)
        f.port.release(auth)
        assertTrue("cancel:17" in f.calls && "release:17" in f.calls)
        assertFalse("create-surface" in f.calls)
    }
}
