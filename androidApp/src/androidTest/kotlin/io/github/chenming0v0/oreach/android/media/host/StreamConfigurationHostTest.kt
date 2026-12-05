// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host

import android.os.Build
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import io.github.chenming0v0.oreach.android.media.app.ProductionHostDeviceHarness
import io.github.chenming0v0.oreach.media.host.EncoderSelection
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

class StreamConfigurationHostTest {
    @Test fun encoderPolicyRejectsOutOfRangeWithoutClamping() {
        for (type in listOf(StreamConfigurationHostSystemTest::class.java,
            io.github.chenming0v0.oreach.android.media.StreamConfigurationClientSystemTest::class.java)) {
            for (method in type.declaredMethods.filter { it.getAnnotation(Test::class.java) != null })
                assertEquals("JUnit系统入口必须返回void：${method.name}", Void.TYPE, method.returnType)
        }
        val bridge = HostCaptureBridge::class.java
        assertEquals(String::class.java, bridge.getMethod("configureStream", Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).returnType)
        assertEquals(Int::class.javaPrimitiveType, bridge.getMethod("readVideo", java.nio.ByteBuffer::class.java, LongArray::class.java).returnType)
        assertEquals(Void.TYPE, bridge.getMethod("requestSyncFrame").returnType)
        assertEquals(14000000, EncoderSelection.bitrateBps(14000))
        assertEquals(1200000, EncoderSelection.bitrateBps(1200))
        assertEquals(30000000, EncoderSelection.bitrateBps(30000))
        assertEquals(500000000, EncoderSelection.bitrateBps(500000))
        for (value in listOf(-1, 0, 500001, Int.MAX_VALUE))
            assertNotNull(runCatching { EncoderSelection.bitrateBps(value) }.exceptionOrNull())
    }
    @Test fun deviceDeclarationUsesTheSameEncoderForEveryPublishedCandidate() {
        val candidates = EncoderSelection.candidates(1280, 720, 30, 8000000, null)
        assertTrue("云端默认回归要求真实 H264 Surface 编码器", candidates.isNotEmpty())
        for (codec in candidates) {
            val envelope = EncoderSelection.envelopes(codec, 1280, 720, 144f).getJSONObject(0)
            val modes = EncoderSelection.modes(codec, 1280, 720, 144f, 0)
            assertEquals(codec.name, envelope.getString("implementation"))
            for (index in 0 until modes.length()) {
                val mode = modes.getJSONObject(index)
                assertEquals(codec.name, mode.getString("encoder_name"))
                assertEquals("DeviceDeclared", mode.getString("level"))
                if (mode.getInt("fps") <= envelope.getInt("max_fps")) {
                    assertTrue(mode.isNull("unsupported_reason"))
                    assertTrue(EncoderSelection.supports(codec, 1280, 720, mode.getInt("fps"), 8000000))
                }
            }
            assertEquals(30, EncoderSelection.envelopes(codec, 1280, 720, 30f).getJSONObject(0).getInt("max_fps"))
            assertNotNull(EncoderSelection.modeReason(codec, 1280, 720, 120, 60f))
            assertNotNull(EncoderSelection.modeReason(codec, 1920, 1080, 30, 144f))
            if (Build.VERSION.SDK_INT < 29) assertEquals(30, envelope.getInt("max_fps"))
        }
    }
}

/** 与客户端配置测试配对，通过原完整网络链确认首次非默认配置。 */
class StreamConfigurationHostSystemTest {
    @Test fun realInitialConfigurationKeepsCaptureAndDisplay() {
        val args = InstrumentationRegistry.getArguments()
        val fps = (args.getString("streamFps") ?: "30").toInt()
        val budget = (args.getString("streamBitrateKbps") ?: "14000").toInt()
        val harness = ProductionHostDeviceHarness(args.getString("formal") == "true")
        try {
            val consent = harness.consent(true)
            assertTrue(consent.ready)
            val before = harness.streamConfigurationObservation()
            val result = harness.streamFor(UUID.randomUUID().toString(), 31_000)
            assertTrue(result.buttonChangedViaGameStream); assertTrue(result.textChangedViaGameStream)
            assertTrue(result.renderedDurationMs >= 30000)
            val after = harness.streamConfigurationObservation()
            val stream = after.getJSONObject("stream")
            assertEquals(consent.captureId, after.getLong("capture_id"))
            assertEquals(before.getInt("projection_identity"), after.getInt("projection_identity"))
            assertEquals(1, after.getInt("virtual_display_creations"))
            assertEquals(after.getInt("initial_virtual_display_identity"), after.getInt("virtual_display_identity"))
            assertEquals(after.getInt("initial_virtual_display_id"), after.getInt("virtual_display_id"))
            assertEquals(1280, stream.getInt("width")); assertEquals(720, stream.getInt("height"))
            assertEquals(fps, stream.getInt("fps")); assertTrue(stream.getBoolean("configured")); assertTrue(stream.getBoolean("stream_accepted"))
            assertEquals(2L, stream.getLong("config_revision"))
            assertTrue(stream.getInt("encoder_bitrate_kbps") in 1 until budget)
            if (budget == 14000) assertNotEquals(8000, stream.getInt("encoder_bitrate_kbps"))
            assertFalse(stream.isNull("first_idr_pts_us")); assertFalse(stream.isNull("first_idr_monotonic_ns"))
            if (fps != 30) assertNotEquals(after.getLong("bootstrap_encoder_instance"), stream.getLong("encoder_instance"))
            else assertEquals(after.getLong("bootstrap_encoder_instance"), stream.getLong("encoder_instance"))
            if (Build.VERSION.SDK_INT >= 29) assertEquals(fps.toDouble(), stream.getDouble("max_fps_to_encoder"), 0.0)
            val rejected = runCatching { harness.captureBridge().configureStream(1280, 720, fps, 8000) }.exceptionOrNull()
            assertNotNull("活动流必须拒绝局部重配", rejected)
            assertEquals(stream.getLong("config_revision"), harness.streamConfigurationObservation().getJSONObject("stream").getLong("config_revision"))
            assertTrue(harness.stop().closed)
        } finally { harness.close() }
    }

    @Test fun realFormalConfigurationAndRestart() {
        val harness = ProductionHostDeviceHarness(formal = true)
        var previousCapture = 0L
        try {
            for (budget in listOf(8000, 14000)) {
                harness.expectStreamConfiguration(budget)
                val consent = harness.consent(true)
                assertTrue(consent.ready && consent.inputAvailable && consent.inputMappable)
                assertTrue(consent.captureId > 0 && consent.captureId != previousCapture)
                previousCapture = consent.captureId
                val result = harness.streamFor(UUID.randomUUID().toString(), 31_000)
                assertTrue(result.renderedDurationMs >= 30000 && result.buttonChangedViaGameStream && result.textChangedViaGameStream)
                val observation = harness.streamConfigurationObservation()
                val stream = observation.getJSONObject("stream")
                assertEquals(2L, stream.getLong("config_revision"))
                assertEquals(1280, stream.getInt("width")); assertEquals(720, stream.getInt("height")); assertEquals(30, stream.getInt("fps"))
                assertTrue(stream.getBoolean("configured") && stream.getBoolean("stream_accepted"))
                assertTrue(stream.getInt("encoder_bitrate_kbps") in 1 until budget)
                assertFalse(stream.isNull("first_idr_pts_us")); assertFalse(stream.isNull("first_idr_monotonic_ns"))
                assertEquals(observation.getLong("bootstrap_encoder_instance"), stream.getLong("encoder_instance"))
                assertEquals(observation.getInt("initial_virtual_display_identity"), observation.getInt("virtual_display_identity"))
                assertEquals(observation.getInt("initial_virtual_display_id"), observation.getInt("virtual_display_id"))
                val stopped = harness.stop()
                assertTrue(stopped.closed && stopped.oldCaptureRejected && stopped.oldGenerationInputRejected)
            }
            harness.saveFormalRounds()
        } finally { harness.close() }
    }

    @Test fun frameworkStopDuringInitialConfiguration() {
        val stage = requireNotNull(InstrumentationRegistry.getArguments().getString("revokeStage"))
        check(stage in listOf("input_paused", "detached", "before_codec", "codec_started", "before_attach", "attached"))
        val harness = ProductionHostDeviceHarness()
        harness.expectStreamConfiguration(14000)
        val reached = AtomicReference<HostCaptureBridge?>()
        HostCaptureBridge.configurationObserverForVerification = { bridge, current ->
            if (current == stage) {
                harness.rememberCaptureForVerification(bridge)
                reached.set(bridge)
                bridge.stopProjectionForVerification()
                val deadline = SystemClock.elapsedRealtime() + 5000
                while (bridge.isAuthorized() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(10)
                check(!bridge.isAuthorized()) { "框架 onStop 未在指定重配阶段撤销授权" }
            }
        }
        try {
            val consent = runCatching { harness.consent(true) }
            if (consent.isFailure && reached.get() == null) throw requireNotNull(consent.exceptionOrNull())
            val deadline = SystemClock.elapsedRealtime() + 90000
            while (reached.get() == null && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50)
            val bridge = requireNotNull(reached.get()) { "指定重配阶段未执行，不能跳过或记为成功" }
            val revokedDeadline = SystemClock.elapsedRealtime() + 5000
            while (bridge.isAuthorized() && SystemClock.elapsedRealtime() < revokedDeadline) SystemClock.sleep(10)
            assertFalse(bridge.isAuthorized())
            assertNotNull(runCatching { bridge.configureStream(1280, 720, 30, 8000) }.exceptionOrNull())
            val stopped = harness.stop()
            assertTrue(stopped.closed); assertTrue(stopped.oldCaptureRejected); assertTrue(stopped.oldGenerationInputRejected)
            harness.saveConfigurationRevocation(stage, bridge, stopped)
        } finally {
            HostCaptureBridge.configurationObserverForVerification = null
            harness.close()
        }
    }
}
