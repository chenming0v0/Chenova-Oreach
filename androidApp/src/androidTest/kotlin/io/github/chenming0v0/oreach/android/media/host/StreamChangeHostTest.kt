// SPDX-License-Identifier: AGPL-3.0-only
package io.github.chenming0v0.oreach.android.media.host

import android.content.Intent
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.github.chenming0v0.oreach.android.OreachApplication
import io.github.chenming0v0.oreach.android.media.CloudMediaFixtureActivity
import io.github.chenming0v0.oreach.android.media.StreamConfigurationEvidence
import io.github.chenming0v0.oreach.android.media.app.ProductionHostDeviceHarness
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class StreamChangeHostTest {
    @Test fun privateJniMethodsKeepExactTypes() {
        val type = HostCaptureBridge::class.java
        assertEquals(Boolean::class.javaPrimitiveType, type.getMethod("armStreamChange", String::class.java, Long::class.javaPrimitiveType).returnType)
        assertEquals(String::class.java, type.getMethod("configurePreparedStream", String::class.java, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).returnType)
        assertEquals(String::class.java, type.getMethod("streamObservation").returnType)
    }
    @Test fun permitIsSingleUseAndRequiresExactConfigRevision() {
        val owner = CaptureStreamConfiguration({ true }, {}, {}, { _, _, _ -> }, {}, {})
        try {
            owner.bootstrap(0); owner.configure(1280, 720, 30, 7000, 30f)
            val before = requireNotNull(owner.installed)
            assertNotNull(runCatching { owner.configure(1280, 720, 30, 12000, 30f) }.exceptionOrNull())
            assertFalse(owner.armReconfigure("a".repeat(32), before.revision - 1))
            assertTrue(owner.armReconfigure("a".repeat(32), before.revision))
            assertTrue(owner.armReconfigure("a".repeat(32), before.revision))
            assertFalse(owner.armReconfigure("b".repeat(32), before.revision))
            owner.configurePrepared("a".repeat(32), 1280, 720, 30, 12000, 30f)
            assertSame(before.encoder, owner.installed!!.encoder)
            assertEquals(before.revision + 1, owner.installed!!.revision)
            assertFalse(owner.armReconfigure("a".repeat(32), owner.installed!!.revision))
            assertNotNull(runCatching { owner.configurePrepared("a".repeat(32), 1280, 720, 30, 7000, 30f) }.exceptionOrNull())
            assertTrue(owner.armReconfigure("b".repeat(32), owner.installed!!.revision))
            owner.configurePrepared("b".repeat(32), 1280, 720, 30, 7000, 30f)
            assertEquals(before.revision + 2, owner.installed!!.revision)
        } finally { owner.joinDrain(); owner.releaseCodecs() }
    }
    @Test fun sameModeCannotReuseOldOutputAndStopWins() {
        val live = AtomicBoolean(true)
        val owner = CaptureStreamConfiguration({ live.get() }, {}, {}, { _, _, _ -> }, {}, { live.set(false) })
        try {
            owner.bootstrap(0); owner.configure(1280, 720, 30, 7000, 30f)
            assertTrue(owner.armReconfigure("c".repeat(32), owner.installed!!.revision))
            val changed = JSONObject(owner.configurePrepared("c".repeat(32), 1280, 720, 30, 12000, 30f))
            assertTrue(changed.isNull("output_frame-rate")); assertTrue(changed.isNull("output_bitrate"))
            live.set(false); owner.interrupt()
            assertNotNull(runCatching { owner.armReconfigure("d".repeat(32), owner.installed!!.revision) }.exceptionOrNull())
            assertEquals(-1, owner.read(java.nio.ByteBuffer.allocateDirect(1024), LongArray(3)))
        } finally { owner.joinDrain(); owner.releaseCodecs() }
    }
}

class StreamChangeHostSystemTest {
    @Test fun sameProjectionAndVirtualDisplayAcrossTwoChanges(): Unit = runBlocking { runHost("positive") }
    @Test fun frameworkStopDuringPreparedConfiguration(): Unit = runBlocking { runHost("projection_stop") }
    @Test fun clientStopDuringChange(): Unit = runBlocking { runHost("phase_stop") }

    private suspend fun runHost(case: String) = coroutineScope {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        val app = instrumentation.targetContext.applicationContext as OreachApplication
        val directory = File(instrumentation.targetContext.filesDir, "media-fixture").apply { mkdirs() }
        val output = File(instrumentation.targetContext.filesDir, "media-evidence/app").apply { mkdirs() }
        val harness = ProductionHostDeviceHarness()
        harness.expectStreamConfiguration(8000)
        val reached = AtomicBoolean()
        val stage = args.getString("revokeStage") ?: "input_paused"
        var bridge: HostCaptureBridge? = null
        val observations = JSONArray()
        val monitorLock = Any()
        var monitor: Job? = null
        var fixture: ActivityScenario<CloudMediaFixtureActivity>? = null
        val document = JSONObject().put("case", case).put("status", "running").put("binding", StreamConfigurationEvidence.binding())
            .put("stream_fps", (args.getString("streamFps") ?: "30").toInt())
        fun save() = synchronized(monitorLock) {
            val attempt = harness.configurationAttempt()
            document.put("attempt", attempt).put("captures", observations)
            File(output, "stream-change-host-$attempt.json").writeText(document.toString(2))
            File(directory, "stream-change-host.json").writeText(document.toString())
        }
        if (case == "projection_stop") HostCaptureBridge.configurationObserverForVerification = { current, at ->
            if (at == stage && (stage != "input_paused" || JSONObject(current.streamObservation()).optLong("config_revision") >= 2) && reached.compareAndSet(false, true)) {
                current.stopProjectionForVerification()
                val deadline = SystemClock.elapsedRealtime() + 5000
                while (current.isAuthorized() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(10)
                check(!current.isAuthorized()) { "系统onStop未撤销本次批准" }
            }
        }
        try {
            val consent = harness.consent(true); check(consent.ready)
            bridge = harness.captureBridge()
            document.put("capture_id", consent.captureId).put("context", StreamConfigurationEvidence.context(app))
            val first = harness.streamConfigurationObservation()
            document.put("initial", first)
            monitor = launch(Dispatchers.IO) {
                var previous = 0L
                while (isActive) {
                    val observed = runCatching { harness.streamConfigurationObservation() }.getOrNull()
                    if (observed != null) {
                        val stream = observed.getJSONObject("stream")
                        val revision = stream.optLong("config_revision")
                        if (revision >= 2 && revision >= previous && stream.optBoolean("configured") && !stream.isNull("first_idr_pts_us")) {
                            synchronized(monitorLock) {
                                if (revision > previous) observations.put(observed)
                                else observations.put(observations.length() - 1, observed)
                                previous = revision; save()
                            }
                        }
                    }
                    delay(20)
                }
            }
            if (case == "positive") {
                val result = harness.streamFor(UUID.randomUUID().toString(), 170_000)
                check(result.renderedDurationMs >= 30_000 && result.buttonChangedViaGameStream && result.textChangedViaGameStream)
                withTimeout(5000) { while (synchronized(monitorLock) { observations.length() } < 3) delay(20) }
                synchronized(monitorLock) {
                    check(observations.length() == 3)
                    for (index in 0..2) {
                        val value = observations.getJSONObject(index)
                        check(value.getLong("capture_id") == consent.captureId)
                        for (key in listOf("projection_identity", "virtual_display_identity", "virtual_display_id")) check(value.get(key) == first.get(key))
                        check(value.getInt("virtual_display_creations") == 1)
                        check(value.getJSONObject("stream").getLong("config_revision") == index + 2L)
                    }
                }
            } else {
                val nonce = UUID.randomUUID().toString()
                fixture = ActivityScenario.launch(Intent(instrumentation.targetContext, CloudMediaFixtureActivity::class.java)
                    .putExtra("nonce", nonce).putExtra("audio", false))
                val path = File(directory, "fixture.json")
                withTimeout(5000) {
                    while (runCatching { JSONObject(path.readText()).optString("nonce") }.getOrNull() != nonce) delay(20)
                }
                path.writeText(JSONObject(path.readText()).put("attempt", harness.configurationAttempt()).toString())
                withTimeout(130_000) { while (app.media.state.value.phase != "closed") delay(20) }
                if (case == "projection_stop") check(reached.get()) { "目标重配阶段未执行" }
                document.put("revoke_stage", if (case == "projection_stop") stage else JSONObject.NULL)
                    .put("stop_phase", args.getString("stopPhase") ?: JSONObject.NULL)
            }
            monitor?.cancelAndJoin(); monitor = null
            val stopped = harness.stop()
            check(stopped.closed && stopped.oldCaptureRejected && stopped.oldGenerationInputRejected)
            check(!requireNotNull(bridge).isAuthorized())
            document.put("closed", true).put("old_capture_rejected", true).put("old_input_rejected", true)
                .put("final", JSONObject(requireNotNull(bridge).capabilityObservation())).put("status", "passed")
        } finally {
            monitor?.cancelAndJoin(); HostCaptureBridge.configurationObserverForVerification = null
            save(); fixture?.close(); harness.close()
        }
    }
}
