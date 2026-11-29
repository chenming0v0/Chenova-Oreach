// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.client

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.chenming0v0.oreach.android.MainActivity
import io.github.chenming0v0.oreach.media.client.NativeBridge
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class AndroidMediaSinkTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val args get() = InstrumentationRegistry.getArguments()
    private fun packets(name: String): List<ByteArray> = instrumentation.context.assets.open("android-media/$name").use { input ->
        val data = DataInputStream(input); val packets = mutableListOf<ByteArray>()
        while (true) {
            val first = data.read(); if (first < 0) break
            val length = (first shl 24) or (data.readUnsignedByte() shl 16) or (data.readUnsignedByte() shl 8) or data.readUnsignedByte()
            require(length in 1..16 * 1024 * 1024)
            packets.add(ByteArray(length).also { data.readFully(it) })
        }
        packets
    }
    private fun attach(scenario: ActivityScenario<MainActivity>): SurfaceView {
        val ready = CountDownLatch(1); lateinit var view: SurfaceView
        scenario.onActivity { activity ->
            view = SurfaceView(activity)
            view.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) { ready.countDown() }
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) { }
                override fun surfaceDestroyed(holder: SurfaceHolder) { NativeBridge.detachSurface(holder.surface) }
            })
            activity.setContentView(FrameLayout(activity).apply { addView(view, FrameLayout.LayoutParams(-1, -1)) })
        }
        assertTrue("真实 Surface 创建超时", ready.await(10, TimeUnit.SECONDS)); return view
    }
    private fun snapshot(view: SurfaceView, name: String): Long {
        val bitmap = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
        val ready = CountDownLatch(1); var result = -1
        PixelCopy.request(view, bitmap, { result = it; ready.countDown() }, Handler(Looper.getMainLooper()))
        assertTrue("PixelCopy 超时", ready.await(5, TimeUnit.SECONDS)); assertEquals(PixelCopy.SUCCESS, result)
        val colors = mutableSetOf<Int>(); var hash = 17L
        for (y in 0 until 720 step 24) for (x in 0 until 1280 step 24) {
            val pixel = bitmap.getPixel(x, y); colors.add(pixel); hash = hash * 31 + pixel
        }
        assertTrue("解码画面必须包含真实变化的色块", colors.size > 20)
        val dir = File(instrumentation.targetContext.getExternalFilesDir(null), "media-evidence").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle(); return hash
    }
    private fun waitFor(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10000
        while (!condition() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(10)
        assertTrue(message, condition())
    }
    @Test fun unavailableCodecDoesNotHoldSurfaceOrBlockNextConnection() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val view = attach(scenario)
            try {
                NativeSinkFixture.open(view.holder.surface, "oreach.decoder.does.not.exist")
                fail("不存在的 decoder 必须返回具体失败")
            } catch (expected: IllegalStateException) { assertTrue(expected.message.orEmpty().contains("-12")) }
            val handle = NativeSinkFixture.open(view.holder.surface, args.getString("mediaCodec", ""))
            assertEquals(0, NativeSinkFixture.close(handle))
        }
    }
    @Test fun realSurfaceOpusRecoveryAndSecondConnection() {
        val video = packets("video.au"); val audio = packets("audio.opus")
        assertTrue(video.size >= 120); assertTrue(audio.size >= 150)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            repeat(2) { pass ->
                val surface = attach(scenario)
                val handle = NativeSinkFixture.open(surface.holder.surface, args.getString("mediaCodec", ""))
                assertTrue(handle != 0L)
                var closed = false
                try {
                    var audioIndex = 0; val start = SystemClock.elapsedRealtime(); var firstHash = 0L
                    for (i in video.indices) {
                        val target = start + i * 1000L / 30
                        if (target > SystemClock.elapsedRealtime()) SystemClock.sleep(target - SystemClock.elapsedRealtime())
                        val rc = NativeSinkFixture.video(handle, video[i], i + 1L, i * 1_000_000L / 30)
                        assertTrue("video submit=$rc", rc == 0 || rc == 1)
                        while (audioIndex < audio.size && audioIndex * 20 <= i * 1000 / 30) {
                            assertEquals(0, NativeSinkFixture.audio(handle, audio[audioIndex++]));
                        }
                        if (i == 45) { waitFor("真实首帧未呈现") { NativeSinkFixture.stats(handle)[1] > 0 }; firstHash = snapshot(surface, "pass-$pass-before") }
                    }
                    waitFor("至少呈现 60 帧") { NativeSinkFixture.stats(handle)[1] >= 60 }
                    waitFor("AudioTrack 播放头没有推进") { NativeSinkFixture.stats(handle)[2] >= 48000 }
                    assertNotEquals(firstHash, snapshot(surface, "pass-$pass-after"))
                    val before = NativeSinkFixture.stats(handle)
                    assertEquals(1, NativeSinkFixture.video(handle, byteArrayOf(3, 4, 5, 6), 10000, 9_000_000))
                    assertTrue(NativeSinkFixture.stats(handle)[3] > before[3])
                    // 下一完整 IDR 含 SPS/PPS；恢复必须再次收到真实呈现回调。
                    for (i in 0 until 30) {
                        assertTrue(NativeSinkFixture.video(handle, video[i], 10001L + i, 10_000_000L + i * 33333) >= 0)
                        SystemClock.sleep(34)
                    }
                    waitFor("IDR 后没有恢复呈现") { NativeSinkFixture.stats(handle)[1] > before[1] }
                    val final = NativeSinkFixture.stats(handle); assertEquals(0L, final[4])
                    val evidence = JSONObject().put("pass", pass).put("decoded", final[0]).put("presented", final[1])
                        .put("audio_played_frames", final[2]).put("idr_requests", final[3]).put("last_pts_us", final[5])
                        .put("sdk", android.os.Build.VERSION.SDK_INT).put("abi", android.os.Build.SUPPORTED_ABIS[0])
                        .put("statistics", JSONObject(NativeSinkFixture.statistics(handle)))
                    val dir = File(instrumentation.targetContext.getExternalFilesDir(null), "media-evidence").apply { mkdirs() }
                    File(dir, "sink-$pass.json").writeText(evidence.toString(2))
                    // Activity 重建触发真实 surfaceDestroyed，仍活跃的 sink 必须立即停止呈现。
                    scenario.recreate()
                    val stopped = NativeSinkFixture.stats(handle)[1]
                    NativeSinkFixture.video(handle, video[0], 20000, 20_000_000)
                    SystemClock.sleep(100)
                    assertEquals("detach 后不得继续呈现", stopped, NativeSinkFixture.stats(handle)[1])
                    assertEquals(0, NativeSinkFixture.close(handle)); closed = true
                    scenario.onActivity { it.setContentView(FrameLayout(it)) }
                } finally { if (!closed) assertEquals(0, NativeSinkFixture.close(handle)) }
            }
        }
    }
}
