// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.os.SystemClock
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.chenming0v0.oreach.android.MainActivity
import io.github.chenming0v0.oreach.media.client.NativeBridge
import io.github.chenming0v0.oreach.media.client.SessionAudioOutput
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 复用生产 C ABI 夹具，验证 JNI 全局 Surface 引用与 Java 所有者确实相同。 */
@RunWith(AndroidJUnit4::class)
class SessionVolumeNativeSinkTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private fun attach(scenario: ActivityScenario<MainActivity>): SurfaceView {
        val ready = CountDownLatch(1)
        lateinit var view: SurfaceView
        scenario.onActivity { activity ->
            view = SurfaceView(activity)
            view.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) = Unit
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                    if (holder.surface.isValid && width > 0 && height > 0) ready.countDown()
                }
                override fun surfaceDestroyed(holder: SurfaceHolder) { NativeBridge.detachSurface(holder.surface) }
            })
            activity.setContentView(FrameLayout(activity).apply { addView(view, FrameLayout.LayoutParams(-1, -1)) })
        }
        assertTrue("云端 Surface 创建超时", ready.await(10, TimeUnit.SECONDS))
        return view
    }
    private fun packets(): List<ByteArray> = instrumentation.context.assets.open("android-media/audio.opus").use { stream ->
        val data = DataInputStream(stream)
        buildList {
            while (true) {
                val first = data.read()
                if (first < 0) break
                val size = (first shl 24) or (data.readUnsignedByte() shl 16) or (data.readUnsignedByte() shl 8) or data.readUnsignedByte()
                require(size in 1..65536)
                add(ByteArray(size).also { data.readFully(it) })
            }
        }
    }
    @Test fun nativeOwnerVolumeKeepsOpusPlaybackAndResetsAfterReconnect() {
        val packets = packets()
        assertTrue(packets.size >= 60)
        val evidence = JSONArray()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val view = attach(scenario)
            var previous: SessionAudioOutput? = null
            repeat(2) { pass ->
                val session = SessionAudioOutput.register(view.holder.surface) {}
                var handle = 0L
                try {
                    assertEquals(-1, session.volumePercent())
                    handle = NativeSinkFixture.open(view.holder.surface, InstrumentationRegistry.getArguments().getString("mediaCodec", ""))
                    assertTrue(handle != 0L)
                    assertEquals(100, session.volumePercent())
                    previous?.let { old ->
                        assertEquals(-1, old.volumePercent())
                        try { old.setVolume(1); fail("旧 sink 不得改变重连后的音量") }
                        catch (expected: IllegalStateException) { /* 旧登记已关闭。 */ }
                    }
                    for ((index, percent) in listOf(0, 37, 100).withIndex()) {
                        val before = NativeSinkFixture.stats(handle)[2]
                        assertEquals(percent, session.setVolume(percent))
                        assertEquals(percent, session.volumePercent())
                        repeat(20) { packet ->
                            assertEquals(0, NativeSinkFixture.audio(handle, packets[index * 20 + packet]))
                            SystemClock.sleep(20)
                        }
                        val deadline = SystemClock.elapsedRealtime() + 5_000
                        while (NativeSinkFixture.stats(handle)[2] <= before && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(10)
                        val played = NativeSinkFixture.stats(handle)[2]
                        assertTrue("静音和调音量后真实播放头仍须增长", played > before)
                        assertEquals(0L, NativeSinkFixture.stats(handle)[4])
                        evidence.put(JSONObject().put("pass", pass).put("percent", percent).put("confirmed", session.volumePercent())
                            .put("played_before", before).put("played_after", played))
                    }
                } finally {
                    try { if (handle != 0L) assertEquals(0, NativeSinkFixture.close(handle)) }
                    finally { session.close() }
                }
                assertEquals(-1, session.volumePercent())
                previous = session
            }
        }
        val directory = File(requireNotNull(instrumentation.targetContext.getExternalFilesDir(null)), "media-evidence")
        check(directory.isDirectory || directory.mkdirs())
        File(directory, "session-volume.json").writeText(JSONObject().put("source", "production_jni_audio_track")
            .put("sdk", android.os.Build.VERSION.SDK_INT).put("samples", evidence).toString(2))
    }
}
