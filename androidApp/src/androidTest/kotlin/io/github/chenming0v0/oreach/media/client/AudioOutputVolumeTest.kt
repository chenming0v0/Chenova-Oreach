// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.media.client

import android.graphics.SurfaceTexture
import android.media.AudioManager
import android.media.AudioTrack
import android.view.Surface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** 仅云端 instrumentation：真实 AudioTrack 返回码、生命周期及 Java 所有者引用。 */
@RunWith(AndroidJUnit4::class)
class AudioOutputVolumeTest {
    private fun output() = AudioOutput(object : DecoderEvents {
        override fun decoded(frame: Long, ptsUs: Long) = Unit
        override fun presented(frame: Long, ptsUs: Long, renderTimeNs: Long) = Unit
        override fun played(frames: Long, monotonicNs: Long) = Unit
        override fun needIdr() = Unit
        override fun surfaceLost() = Unit
        override fun failed(status: Int, stage: String, detail: String) = Unit
    })
    private fun track(output: AudioOutput) = AudioOutput::class.java.getDeclaredField("track").run {
        isAccessible = true; get(output) as AudioTrack?
    }
    private fun rememberedVolume(output: AudioOutput) = AudioOutput::class.java.getDeclaredField("volumePercent").run {
        isAccessible = true; getInt(output)
    }
    private fun attachedOutput(session: SessionAudioOutput) = SessionAudioOutput::class.java.getDeclaredField("output").run {
        isAccessible = true; (get(session) as AtomicReference<*>).get()
    }
    private fun rejects(block: () -> Unit): Exception {
        try {
            block()
        } catch (expected: IllegalArgumentException) {
            return expected
        } catch (expected: IllegalStateException) {
            return expected
        }
        throw AssertionError("不可用操作必须失败")
    }
    @Test fun boundariesApplyToSameTrackAndLeaveSystemVolumeUnchanged() {
        val audio = output()
        val manager = InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(AudioManager::class.java)
        val systemVolume = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
        try {
            assertEquals(-1, audio.volumePercent())
            rejects { audio.setVolume(50) }
            assertEquals(0, audio.setup(48000, 2, 3, 960))
            assertEquals(-1, audio.volumePercent())
            val original = requireNotNull(track(audio))
            assertEquals(0, audio.start())
            assertEquals(100, audio.volumePercent())
            for (percent in listOf(0, 1, 37, 99, 100)) {
                assertEquals(percent, audio.setVolume(percent))
                assertEquals(percent, audio.volumePercent())
                assertSame("调音量不得重建 AudioTrack", original, track(audio))
                assertEquals(systemVolume, manager.getStreamVolume(AudioManager.STREAM_MUSIC))
            }
            audio.stop()
            assertEquals(-1, audio.volumePercent())
            rejects { audio.setVolume(60) }
        } finally { assertEquals(0, audio.cleanup()) }
        assertNull(track(audio))
    }
    @Test fun invalidPercentPreservesSuccessfulVolumeAndDoesNotNotify() {
        val audio = output()
        val changes = AtomicInteger()
        audio.observeVolume(object : AudioOutput.VolumeListener {
            override fun changed() { changes.incrementAndGet() }
            override fun released() = Unit
        })
        try {
            assertEquals(0, audio.setup(48000, 2, 3, 960))
            assertEquals(0, audio.start())
            assertEquals(37, audio.setVolume(37))
            val before = changes.get()
            for (percent in listOf(-1, 101)) {
                assertTrue(rejects { audio.setVolume(percent) } is IllegalArgumentException)
                assertEquals(37, audio.volumePercent())
            }
            assertEquals(before, changes.get())
        } finally { assertEquals(0, audio.cleanup()) }
    }
    @Test fun frameworkErrorDoesNotCommitRequestedVolume() {
        val audio = output()
        try {
            assertEquals(0, audio.setup(48000, 2, 3, 960))
            assertEquals(0, audio.start())
            assertEquals(37, audio.setVolume(37))
            // 用真实平台释放制造 ERROR_INVALID_OPERATION；不伪造 AudioTrack 的返回值。
            synchronized(audio) {
                requireNotNull(track(audio)).release()
                val failure = rejects { audio.setVolume(82) }
                assertTrue(failure.message.orEmpty(), failure.message.orEmpty().contains("AudioTrack.setVolume="))
                assertEquals(37, rememberedVolume(audio))
            }
            assertEquals(-1, audio.volumePercent())
        } finally {
            audio.cleanup() // 已释放 track 的 pause 可以报错；仍必须清引用，并允许重试完成。
            assertNull(track(audio))
            assertEquals(0, audio.cleanup())
        }
    }
    @Test fun cleanupClearsClaimEvenWithoutAudioSetup() {
        val texture = SurfaceTexture(false)
        val surface = Surface(texture)
        try {
            for (setup in listOf(false, true)) {
                val session = SessionAudioOutput.register(surface) {}
                val audio = output()
                try {
                    SessionAudioOutput.attach(surface, audio)
                    assertSame(audio, attachedOutput(session))
                    if (setup) {
                        assertEquals(0, audio.setup(48000, 2, 3, 960))
                        assertEquals(0, audio.start())
                        assertEquals(25, session.setVolume(25))
                    }
                    assertEquals(0, audio.cleanup())
                    assertNull(attachedOutput(session))
                    assertEquals(-1, session.volumePercent())
                    rejects { session.setVolume(50) }
                } finally { session.close(); assertEquals(0, audio.cleanup()) }
            }
        } finally { surface.release(); texture.release() }
    }
}
