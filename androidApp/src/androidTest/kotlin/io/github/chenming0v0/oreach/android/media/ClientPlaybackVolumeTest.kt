// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media

import android.graphics.SurfaceTexture
import android.view.Surface
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.chenming0v0.oreach.android.media.client.ClientInputMapper
import io.github.chenming0v0.oreach.domain.MediaAuthorization
import io.github.chenming0v0.oreach.domain.MediaRole
import io.github.chenming0v0.oreach.domain.MediaTarget
import io.github.chenming0v0.oreach.media.client.NativeBridge
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 在云端调用生产本地所有者和真实 AudioTrack；授权检查夹具只提供允许/撤销结果。 */
@RunWith(AndroidJUnit4::class)
class ClientPlaybackVolumeTest {
    private val auth = MediaAuthorization("route", "profile", "session", "peer", "key", MediaRole.Client, 7uL, Long.MAX_VALUE)
    private val target = MediaTarget(11uL, 3uL)
    private class Fixture : AutoCloseable {
        var state = MediaUiState()
        var authorized = true
        val volume = ClientPlaybackVolume({ state }) { authorized }
        private val surfaces = mutableListOf<Pair<SurfaceTexture, Surface>>()
        private val bridges = mutableListOf<NativeBridge>()
        fun surface(): Surface {
            val texture = SurfaceTexture(false)
            return Surface(texture).also { surfaces += texture to it }
        }
        fun register(auth: MediaAuthorization, target: MediaTarget, id: Long, surface: Surface) {
            state = MediaUiState(authorization = auth, phase = "streaming", mediaId = target.mediaId.toLong(), generation = target.generation.toLong())
            volume.register(auth, id, surface)
            volume.bind(auth, target)
        }
        fun bridge(surface: Surface) = NativeBridge(0L, surface).also { bridges += it }
        fun start(bridge: NativeBridge) {
            assertEquals(0, bridge.audioSetup(48000, 2, 3, 960))
            assertEquals(0, bridge.audioStart())
        }
        override fun close() {
            volume.clear()
            try { bridges.forEach { assertEquals(0, it.audioCleanup()) } }
            finally { surfaces.forEach { (texture, surface) -> surface.release(); texture.release() } }
        }
    }
    private fun rejects(block: () -> Unit) {
        try {
            block()
        } catch (expected: IllegalArgumentException) {
            return
        } catch (expected: IllegalStateException) {
            return
        }
        throw AssertionError("旧所有者或不可用音频不应成功")
    }
    @Test fun setupAndStreamingAreBothRequiredAndHostNeverPublishes() = Fixture().use { f ->
        assertNull(f.volume.percent(auth))
        val surface = f.surface()
        f.register(auth, target, 1, surface)
        val bridge = f.bridge(surface)
        assertNull(f.volume.percent(auth))
        rejects { f.volume.setVolume(auth, target, 50) }
        assertEquals(0, bridge.audioSetup(48000, 2, 3, 960))
        assertNull(f.volume.percent(auth))
        assertEquals(0, bridge.audioStart())
        assertEquals(100, f.volume.percent(auth))
        for (phase in listOf("pairing", "stopping", "closed", "failed")) {
            f.state = f.state.copy(phase = phase)
            assertNull(f.volume.percent(auth))
            rejects { f.volume.setVolume(auth, target, 50) }
        }
        f.state = f.state.copy(phase = "streaming", host = true)
        assertNull(f.volume.percent(auth))
        rejects { f.volume.setVolume(auth, target, 50) }
        f.volume.clear()
        rejects { f.volume.register(auth.copy(role = MediaRole.Host), 2, surface) }
    }
    @Test fun controlAndWatchBothApplyAndReadBackLocalVolume() = Fixture().use { f ->
        val surface = f.surface()
        f.register(auth, target, 1, surface)
        f.start(f.bridge(surface))
        for (input in listOf(true, false)) {
            f.state = f.state.copy(input = ClientInputMapper.Capabilities(input, input, input, input, input, input, input))
            for (percent in listOf(0, 42, 100)) {
                assertEquals(percent, f.volume.setVolume(auth, target, percent))
                assertEquals(percent, f.volume.percent(auth))
            }
        }
        rejects { f.volume.setVolume(auth, target, -1) }
        rejects { f.volume.setVolume(auth, target, 101) }
        assertEquals(100, f.volume.percent(auth))
    }
    @Test fun targetAuthorizationAndRevocationRejectWithoutChangingTrack() = Fixture().use { f ->
        val surface = f.surface()
        f.register(auth, target, 1, surface)
        f.start(f.bridge(surface))
        assertEquals(29, f.volume.setVolume(auth, target, 29))
        rejects { f.volume.setVolume(auth, target.copy(mediaId = 12uL), 80) }
        rejects { f.volume.setVolume(auth, target.copy(generation = 4uL), 80) }
        rejects { f.volume.setVolume(auth.copy(sessionId = "other"), target, 80) }
        rejects { f.volume.setVolume(auth.copy(generation = 8uL), target, 80) }
        f.authorized = false
        assertNull(f.volume.percent(auth))
        rejects { f.volume.setVolume(auth, target, 80) }
        f.authorized = true
        assertEquals(29, f.volume.percent(auth))
        f.state = f.state.copy(generation = 4)
        assertNull(f.volume.percent(auth))
        rejects { f.volume.setVolume(auth, target, 80) }
    }
    @Test fun stopReconnectAndLateOldCallbacksCannotChangeNewOwner() = Fixture().use { f ->
        val firstSurface = f.surface()
        f.register(auth, target, 1, firstSurface)
        val old = f.bridge(firstSurface)
        f.start(old)
        assertEquals(0, f.volume.setVolume(auth, target, 0))
        old.audioStop()
        assertNull(f.volume.percent(auth))
        rejects { f.volume.setVolume(auth, target, 50) }
        f.volume.clear()
        val nextAuth = auth.copy(sessionId = "next", generation = 8uL)
        val nextTarget = target.copy(mediaId = 12uL, generation = 4uL)
        val nextSurface = f.surface()
        f.register(nextAuth, nextTarget, 2, nextSurface)
        f.start(f.bridge(nextSurface))
        assertEquals(100, f.volume.percent(nextAuth))
        assertEquals(63, f.volume.setVolume(nextAuth, nextTarget, 63))
        assertEquals(0, old.audioCleanup())
        f.volume.clear(1)
        f.volume.bind(auth, target)
        rejects { f.volume.setVolume(auth, target, 5) }
        assertEquals(63, f.volume.percent(nextAuth))
    }
    @Test fun stopBeforeNativeCreationDoesNotClaimNextSession() = Fixture().use { f ->
        val oldSurface = f.surface()
        f.register(auth, target, 1, oldSurface)
        f.volume.clear()
        val nextAuth = auth.copy(sessionId = "next")
        val nextTarget = target.copy(mediaId = 12uL)
        val nextSurface = f.surface()
        f.register(nextAuth, nextTarget, 2, nextSurface)
        val late = f.bridge(oldSurface)
        f.start(late)
        assertNull(f.volume.percent(nextAuth))
        f.start(f.bridge(nextSurface))
        assertEquals(100, f.volume.percent(nextAuth))
        late.audioStop()
        assertEquals(0, late.audioCleanup())
        assertEquals(100, f.volume.percent(nextAuth))
    }
    @Test fun sameSurfaceReattachPreservesVolumeAndIgnoresOldCleanup() = Fixture().use { f ->
        val surface = f.surface()
        f.register(auth, target, 1, surface)
        var attached = false
        var remembered = 100
        NativeBridge.bindStreamAudio(surface, object : NativeBridge.StreamAudioBinding {
            override fun reattach() {
                if (attached) f.volume.reattach(auth, 1, surface, target)
                attached = true
            }
            override fun volume() = remembered
            override fun rememberVolume(percent: Int) { remembered = percent }
        })
        try {
            val old = f.bridge(surface); f.start(old)
            assertEquals(43, f.volume.setVolume(auth, target, 43))
            old.audioStop(); assertEquals(0, old.audioCleanup())
            val next = f.bridge(surface); f.start(next)
            assertEquals(43, f.volume.percent(auth))
            assertEquals(0, old.audioCleanup())
            assertEquals(43, f.volume.percent(auth))
        } finally { NativeBridge.unbindStreamAudio(surface) }
    }
    @Test fun clearedOwnerCannotBeRecreatedByLateReattach() = Fixture().use { f ->
        val surface = f.surface()
        f.register(auth, target, 1, surface)
        f.volume.clear()
        rejects { f.volume.reattach(auth, 1, surface, target) }
        val nextAuth = auth.copy(sessionId = "next")
        val nextTarget = target.copy(mediaId = 12uL)
        val nextSurface = f.surface()
        f.register(nextAuth, nextTarget, 2, nextSurface)
        rejects { f.volume.reattach(auth, 1, surface, target) }
        f.start(f.bridge(nextSurface))
        assertEquals(100, f.volume.percent(nextAuth))
    }

}
